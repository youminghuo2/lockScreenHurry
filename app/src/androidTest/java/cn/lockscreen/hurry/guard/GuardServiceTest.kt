package cn.lockscreen.hurry.guard

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import cn.lockscreen.hurry.HurryApplication
import cn.lockscreen.hurry.MainActivity
import cn.lockscreen.hurry.core.GuardPhase
import kotlinx.coroutines.delay
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** 仅显式授权的专用模拟器执行，不改 PIN，也不伪造系统解锁广播。 */
@RunWith(AndroidJUnit4::class)
class GuardServiceTest {
    @Test
    fun stopNeedsValidPinAndPersistedStateStaysDisarmed(): Unit = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue("服务集成测试需显式开启", arguments.getString("guardIntegration") == "true")
        assumeTrue("仅允许专用 Android 模拟器", Build.HARDWARE in setOf("ranchu", "goldfish"))
        val pin = arguments.getString("guardTestPin") ?: ""
        assumeTrue("请提供该模拟器已设置的测试 PIN", pin.length in setOf(4, 6) && pin.all { it in '0'..'9' })

        val context = instrumentation.targetContext
        val store = (context.applicationContext as HurryApplication).securityStore
        val initial = store.settings.first()
        assumeTrue("测试不创建或覆盖 PIN", initial.pinSet)
        assumeTrue("测试 PIN 位数必须匹配设置", pin.length == initial.pinLength)
        assumeFalse("不能干扰已开启的守护", initial.wasGuarding || GuardRuntime.state.value.running)
        assumeFalse("模拟器必须处于已解锁状态", context.getSystemService(KeyguardManager::class.java).isDeviceLocked)
        assumeTrue("提供的测试 PIN 必须匹配", store.verifyPin(pin))

        val wrongPin = if (pin.all { it == '0' }) "1".repeat(pin.length) else "0".repeat(pin.length)
        var started = false
        ActivityScenario.launch(MainActivity::class.java).use {
            try {
                instrumentation.runOnMainSync { GuardService.arm(context) }
                started = true
                awaitStage("启动后进入等待锁屏并保存记录") {
                    GuardRuntime.state.first { it.running && it.guard.phase == GuardPhase.WAITING_FOR_LOCK }
                    store.settings.first { it.wasGuarding }
                }
                instrumentation.runOnMainSync { GuardRuntime.stopWithPin(wrongPin) }
                awaitStage("错误 PIN 应拒绝停止") { GuardRuntime.state.first { !it.checking && it.pinError != null } }
                assertTrue(GuardRuntime.state.value.running)
                assertTrue(store.settings.first().wasGuarding)

                instrumentation.runOnMainSync { GuardRuntime.stopWithPin(pin) }
                awaitStopped(context)
                // 等待先前可能排队的持久化任务，验证退出记录不会被旧状态覆盖。
                delay(300L)
                assertFalse(store.settings.first().wasGuarding)
                assertFalse(GuardRuntime.state.value.running)
            } finally {
                if (started && GuardRuntime.state.value.running) {
                    instrumentation.runOnMainSync { GuardRuntime.stopWithPin(pin) }
                    awaitStopped(context)
                }
            }
        }
    }

    @Test
    fun failedAttemptsUseFrozenLimitAndTriggerAlarm(): Unit = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val store = (context.applicationContext as HurryApplication).securityStore
        val pin = requireTestPin(context)
        val initial = store.settings.first()
        val wrongPin = if (pin.all { it == '0' }) "1".repeat(pin.length) else "0".repeat(pin.length)
        ActivityScenario.launch(MainActivity::class.java).use {
            try {
                store.setMaxAttempts(2)
                instrumentation.runOnMainSync { GuardService.arm(context) }
                awaitArmed(context)
                // 验证开启后的设置修改不能改变本次守护的失败次数阈值。
                store.setMaxAttempts(5)
                assertEquals(2, GuardRuntime.state.value.guard.maxAttempts)
                instrumentation.runOnMainSync {
                    GuardRuntime.stopWithPin(wrongPin)
                    GuardRuntime.onUserLeaveHint()
                }
                awaitStage("首次错误 PIN 应累加失败次数") { GuardRuntime.state.first { !it.checking && it.guard.failedAttempts == 1 } }
                assertEquals(GuardPhase.CHALLENGE, GuardRuntime.state.value.guard.phase)
                assertTrue(GuardRuntime.state.value.guard.backgroundDeadlineElapsedRealtimeMillis != null)
                instrumentation.runOnMainSync { GuardRuntime.stopWithPin(wrongPin) }
                awaitStage("达到冻结阈值应报警") { GuardRuntime.state.first { !it.checking && it.guard.phase == GuardPhase.ALARM } }
                assertTrue(GuardRuntime.state.value.running)
                assertTrue(store.settings.first().wasGuarding)
                instrumentation.runOnMainSync { GuardRuntime.stopWithPin(pin) }
                awaitStopped(context)
            } finally {
                if (GuardRuntime.state.value.running) {
                    instrumentation.runOnMainSync { GuardRuntime.stopWithPin(pin) }
                    awaitStopped(context)
                }
                store.setMaxAttempts(initial.maxAttempts)
            }
        }
    }

    @Test
    fun unconfirmedServiceRecreationRestoresAlarmInsteadOfFreshCountdown(): Unit = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val store = (context.applicationContext as HurryApplication).securityStore
        val pin = requireTestPin(context)
        ActivityScenario.launch(MainActivity::class.java).use {
            var primaryFailure: Throwable? = null
            try {
                instrumentation.runOnMainSync { GuardService.arm(context) }
                awaitArmed(context)
                val originalService = GuardRuntime.service
                instrumentation.runOnMainSync { context.stopService(Intent(context, GuardService::class.java)) }
                awaitStage("模拟非验证销毁：旧服务应退出") {
                    GuardRuntime.state.first { !it.running && !it.starting && GuardRuntime.service == null }
                }
                // Runtime 在 onDestroy 返回之前发布停止状态；等主线程完整退出该回调后再重新启动。
                instrumentation.waitForIdleSync()
                assertTrue(store.settings.first().wasGuarding)
                instrumentation.runOnMainSync { GuardService.arm(context) }
                awaitStage("重建的新服务应直接恢复 ALARM") {
                    GuardRuntime.state.first { it.running && it.guard.phase == GuardPhase.ALARM && GuardRuntime.service !== originalService }
                }
                assertTrue(GuardRuntime.state.value.guard.deadlineElapsedRealtimeMillis == null)
                instrumentation.runOnMainSync { GuardRuntime.stopWithPin(pin) }
                awaitStopped(context)
            } catch (error: Throwable) {
                primaryFailure = error
                throw error
            } finally {
                try {
                    if (GuardRuntime.state.value.running) {
                        instrumentation.runOnMainSync { GuardRuntime.stopWithPin(pin) }
                        awaitStopped(context)
                    }
                } catch (cleanupFailure: Throwable) {
                    if (primaryFailure != null) primaryFailure.addSuppressed(cleanupFailure)
                    else throw cleanupFailure
                }
            }
        }
    }

    /** 所有集成测试只使用专用模拟器已有的 PIN，不改用户凭据或真实锁屏配置。 */
    private suspend fun requireTestPin(context: Context): String {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue("服务集成测试需显式开启", arguments.getString("guardIntegration") == "true")
        assumeTrue("仅允许专用 Android 模拟器", Build.HARDWARE in setOf("ranchu", "goldfish"))
        val pin = arguments.getString("guardTestPin") ?: ""
        val store = (context.applicationContext as HurryApplication).securityStore
        val initial = store.settings.first()
        assumeTrue("请提供该模拟器已有的测试 PIN", initial.pinSet && pin.length == initial.pinLength)
        assumeFalse("不能干扰已开启的守护", initial.wasGuarding || GuardRuntime.state.value.running)
        assumeFalse("模拟器必须处于已解锁状态", context.getSystemService(KeyguardManager::class.java).isDeviceLocked)
        assumeTrue("提供的测试 PIN 必须匹配", store.verifyPin(pin))
        return pin
    }

    /** 等待服务进入真实等待锁屏状态，并确认守护标记已经写入磁盘。 */
    private suspend fun awaitArmed(context: Context) {
        val store = (context.applicationContext as HurryApplication).securityStore
        awaitStage("服务启动进入 WAITING_FOR_LOCK 并保存守护标记") {
            GuardRuntime.state.first { it.running && it.guard.phase == GuardPhase.WAITING_FOR_LOCK }
            store.settings.first { it.wasGuarding }
        }
    }

    /** 等待真实服务退出及持久开关关闭，不能把发出停止请求当作成功。 */
    private suspend fun awaitStopped(context: Context) {
        val store = (context.applicationContext as HurryApplication).securityStore
        awaitStage("正确 PIN 停止服务并保存关闭标记") {
            GuardRuntime.state.first { !it.running && !it.starting }
            store.settings.first { !it.wasGuarding }
        }
    }

    /** 不延长原等待时限；超时明确报告阶段和当前运行状态，避免清理掩盖真正原因。 */
    private suspend fun <T> awaitStage(description: String, block: suspend () -> T): T = try {
        withTimeout(10_000L) { block() }
    } catch (error: TimeoutCancellationException) {
        throw AssertionError("$description；当前服务状态=${GuardRuntime.state.value}", error)
    }
}
