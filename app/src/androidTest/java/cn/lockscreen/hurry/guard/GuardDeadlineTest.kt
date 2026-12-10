package cn.lockscreen.hurry.guard

import android.app.KeyguardManager
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import cn.lockscreen.hurry.HurryApplication
import cn.lockscreen.hurry.MainActivity
import cn.lockscreen.hurry.core.GuardPhase
import cn.lockscreen.hurry.data.SecurityStore
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** 在专用模拟器真实锁屏/解锁，验证服务期限；不伪造系统广播、不修改任何 PIN。 */
@RunWith(AndroidJUnit4::class)
class GuardDeadlineTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()

    @Test
    fun genuineUnlockWithoutInputAlarmsAtSixSecondDeadline(): Unit = runBlocking {
        withGuard { fixture ->
            val challenge = lockAndUnlock(fixture)
            val deadline = requireNotNull(challenge.guard.deadlineElapsedRealtimeMillis)
            assertEquals(6_000L, challenge.guard.confirmationDurationMillis)
            assertEquals(6_000L, challenge.guard.totalDurationMillis)
            assertFalse(challenge.guard.inputStarted)
            assertNull("确认层首次展示不应误触发后台限制", challenge.guard.backgroundDeadlineElapsedRealtimeMillis)
            awaitStage("无输入的真实解锁应到期报警") {
                GuardRuntime.state.first { it.guard.phase == GuardPhase.ALARM }
            }
            val observedAt = SystemClock.elapsedRealtime()
            assertTrue("不能早于绝对期限报警", observedAt >= deadline)
            assertTrue("服务应及时处理到期，而不是停留在确认页", observedAt - deadline <= 2_500L)
            assertEquals(deadline, GuardRuntime.state.value.guard.deadlineElapsedRealtimeMillis)
            assertFalse(GuardRuntime.state.value.guard.inputStarted)
        }
    }

    @Test
    fun wrongPinThenHomeInSilentModeStillPlaysAlarm(): Unit = runBlocking {
        withGuard { fixture ->
            val audio = fixture.context.getSystemService(AudioManager::class.java)
            assumeTrue("需在来电静音、闹钟可响的模拟器运行", audio.ringerMode == AudioManager.RINGER_MODE_SILENT &&
                AlarmPlayer(fixture.context).soundRestriction() == null)
            val challenge = lockAndUnlock(fixture)
            assumeTrue("此场景须允许输错一次后重试", challenge.guard.maxAttempts > 1)
            val wrong = if (fixture.appPin == "0000") "1111" else "0000"
            instrumentation.runOnMainSync {
                GuardRuntime.onInputStarted()
                GuardRuntime.confirm(wrong)
            }
            val latestDeadline = SystemClock.elapsedRealtime() + 6_000L
            val failed = awaitStage("输错后保留一次有期限的重试") {
                GuardRuntime.state.first { !it.checking && it.guard.failedAttempts == 1 }
            }
            val deadline = requireNotNull(failed.guard.deadlineElapsedRealtimeMillis)
            assertTrue("输错后最多等待六秒", deadline <= latestDeadline)
            shell("input keyevent KEYCODE_HOME")
            val alarm = awaitStage("Home 后仍然到期报警") {
                GuardRuntime.state.first { it.guard.phase == GuardPhase.ALARM }
            }
            assertTrue(requireNotNull(alarm.guard.deadlineElapsedRealtimeMillis) <= deadline)
            awaitStage("静音模式下系统应有活动闹钟播放器") {
                while (audio.activePlaybackConfigurations.none { it.audioAttributes.usage == AudioAttributes.USAGE_ALARM }) delay(30L)
            }
            assertEquals(AudioManager.RINGER_MODE_SILENT, audio.ringerMode)
            instrumentation.runOnMainSync { GuardRuntime.confirm(fixture.appPin) }
            awaitStage("正确 PIN 停止本次声音并继续守护") {
                GuardRuntime.state.first { it.running && it.guard.phase == GuardPhase.VERIFIED }
                while (audio.activePlaybackConfigurations.any { it.audioAttributes.usage == AudioAttributes.USAGE_ALARM }) delay(30L)
            }
        }
    }

    @Test
    fun screenStaysOffWhileDeadlineStartsAlarmPlayback(): Unit = runBlocking {
        withGuard { fixture ->
            val power = fixture.context.getSystemService(PowerManager::class.java)
            val audio = fixture.context.getSystemService(AudioManager::class.java)
            assumeTrue("需要闹钟通道可用", AlarmPlayer(fixture.context).soundRestriction() == null)
            lockAndUnlock(fixture)
            instrumentation.runOnMainSync { GuardRuntime.onInputStarted() }
            shell("input keyevent 223")
            val capped = awaitStage("熄屏应收紧确认期限") {
                GuardRuntime.state.first { it.guard.backgroundDeadlineElapsedRealtimeMillis != null }
            }.guard
            val deadline = requireNotNull(capped.deadlineElapsedRealtimeMillis)
            awaitStage("熄屏到期后闹钟播放器应启动") {
                GuardRuntime.state.first { it.guard.phase == GuardPhase.ALARM }
                while (audio.activePlaybackConfigurations.none { it.audioAttributes.usage == AudioAttributes.USAGE_ALARM }) delay(30L)
            }
            assertFalse("播放闹钟无需点亮或解锁屏幕", power.isInteractive)
            assertTrue("应在离开期限到达后启动播放", SystemClock.elapsedRealtime() - deadline in 0L..2_500L)
        }
    }

    @Test
    fun firstInputExtendsOnceAndScreenOffCapSurvivesReturn(): Unit = runBlocking {
        withGuard { fixture ->
            lockAndUnlock(fixture)
            instrumentation.runOnMainSync { GuardRuntime.onInputStarted() }
            val extended = GuardRuntime.state.value.guard
            val extendedDeadline = requireNotNull(extended.deadlineElapsedRealtimeMillis)
            assertTrue(extended.inputStarted)
            assertTrue("4 位 PIN 首次输入应至少留下 9 秒实测余量", extendedDeadline - SystemClock.elapsedRealtime() >= 9_000L)

            shell("input keyevent 223")
            val capped = awaitStage("熄屏必须产生后台期限") {
                GuardRuntime.state.first { it.guard.backgroundDeadlineElapsedRealtimeMillis != null }
            }.guard
            val cappedDeadline = requireNotNull(capped.deadlineElapsedRealtimeMillis)
            assertTrue("熄屏后截止时间只可收紧", cappedDeadline < extendedDeadline)
            assertTrue("熄屏后至多 5 秒报警", cappedDeadline - SystemClock.elapsedRealtime() <= 5_000L)
            assertTrue(cappedDeadline <= requireNotNull(capped.backgroundDeadlineElapsedRealtimeMillis))
            awaitStage("熄屏后设备必须真实锁定") {
                while (!fixture.keyguard.isDeviceLocked) delay(30L)
            }

            unlock(fixture)
            // 返回后重复首位事件也不能重领补时；若 5 秒已用尽，保持 ALARM 同样正确。
            instrumentation.runOnMainSync { GuardRuntime.onInputStarted() }
            val returned = GuardRuntime.state.value.guard
            assertTrue(returned.phase == GuardPhase.CHALLENGE || returned.phase == GuardPhase.ALARM)
            assertEquals(cappedDeadline, returned.deadlineElapsedRealtimeMillis)
            awaitStage("返回前台也必须沿用后台期限报警") {
                GuardRuntime.state.first { it.guard.phase == GuardPhase.ALARM }
            }
            assertEquals(cappedDeadline, GuardRuntime.state.value.guard.deadlineElapsedRealtimeMillis)
        }
    }

    /** 只接受已设置的默认规则及测试凭据，所有场景最终正确停止守护并恢复解锁。 */
    private suspend fun withGuard(block: suspend (Fixture) -> Unit) {
        val fixture = requireFixture()
        ActivityScenario.launch(MainActivity::class.java).use {
            var started = false
            var primaryFailure: Throwable? = null
            try {
                instrumentation.runOnMainSync { GuardService.arm(fixture.context) }
                started = true
                awaitStage("启动后应等待真实锁屏") {
                    GuardRuntime.state.first { it.running && it.guard.phase == GuardPhase.WAITING_FOR_LOCK }
                    fixture.store.settings.first { it.wasGuarding }
                }
                block(fixture)
            } catch (error: Throwable) {
                primaryFailure = error
                throw error
            } finally {
                try {
                    if (started && GuardRuntime.state.value.running) {
                        instrumentation.runOnMainSync { GuardRuntime.stopWithPin(fixture.appPin) }
                        awaitStage("清理：正确 PIN 必须停止服务并持久化关闭") {
                            GuardRuntime.state.first { !it.running && !it.starting }
                            fixture.store.settings.first { !it.wasGuarding }
                        }
                    }
                    unlock(fixture)
                } catch (cleanupFailure: Throwable) {
                    if (primaryFailure != null) primaryFailure.addSuppressed(cleanupFailure)
                    else throw cleanupFailure
                }
            }
        }
    }

    /** 通过系统按键与既有系统 PIN 解锁，依靠真实 USER_PRESENT 驱动服务。 */
    private suspend fun lockAndUnlock(fixture: Fixture): RuntimeState {
        shell("input keyevent 223")
        awaitStage("系统锁屏及服务设防") {
            while (!fixture.keyguard.isDeviceLocked) delay(30L)
            GuardRuntime.state.first { it.guard.phase == GuardPhase.ARMED }
        }
        unlock(fixture)
        return awaitStage("真实解锁后收到系统广播并进入确认") {
            GuardRuntime.state.first { it.guard.phase == GuardPhase.CHALLENGE }
        }
    }

    /** 恢复设备可交互且真正解除 Keyguard，不通过清除锁屏密码绕过验证。 */
    private suspend fun unlock(fixture: Fixture) {
        if (!fixture.context.getSystemService(PowerManager::class.java).isInteractive) {
            shell("input keyevent 224")
        }
        if (fixture.keyguard.isDeviceLocked || fixture.keyguard.isKeyguardLocked) {
            shell("input keyevent 82")
            delay(150L)
            shell("input text ${fixture.devicePin}")
            shell("input keyevent 66")
        }
        awaitStage("系统 PIN 解锁设备") {
            while (fixture.keyguard.isDeviceLocked || fixture.keyguard.isKeyguardLocked) delay(30L)
        }
    }

    /** 安全门槛必须显式满足，不能在真实手机或已有守护中自动执行锁屏测试。 */
    private suspend fun requireFixture(): Fixture {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue("需显式开启守护集成测试", arguments.getString("guardIntegration") == "true")
        assumeTrue("仅允许专用 Android 模拟器", Build.HARDWARE in setOf("ranchu", "goldfish"))
        val appPin = arguments.getString("guardTestPin").orEmpty()
        val devicePin = arguments.getString("deviceTestPin").orEmpty()
        assumeTrue("需提供现有 4 位应用 PIN", appPin.length == 4 && appPin.all { it in '0'..'9' })
        assumeTrue("需提供现有数字系统 PIN", devicePin.length in 4..16 && devicePin.all { it in '0'..'9' })
        val context = instrumentation.targetContext
        val store = (context.applicationContext as HurryApplication).securityStore
        val settings = store.settings.first()
        val keyguard = context.getSystemService(KeyguardManager::class.java)
        assumeTrue("测试不修改 PIN 或默认计时配置", settings.pinSet && settings.pinLength == 4 && settings.confirmationSeconds == 6 && settings.backgroundSeconds == 5)
        assumeFalse("不能干扰已开启的守护", settings.wasGuarding || GuardRuntime.state.value.running || GuardRuntime.state.value.starting)
        assumeTrue("设备需已设置安全锁屏", keyguard.isDeviceSecure)
        assumeFalse("开始前设备必须已解锁", keyguard.isDeviceLocked || keyguard.isKeyguardLocked)
        assumeTrue("测试应用 PIN 必须匹配", store.verifyPin(appPin))
        return Fixture(context, store, keyguard, appPin, devicePin)
    }

    /** 执行单个模拟器输入命令并等待完成；凭据不进入测试输出。 */
    private fun shell(command: String) {
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command)).use { it.readBytes() }
    }

    /** 超时保留具体阶段和无敏感数据的状态，便于区分系统锁屏、广播或期限失败。 */
    private suspend fun <T> awaitStage(description: String, block: suspend () -> T): T = try {
        withTimeout(10_000L) { block() }
    } catch (error: TimeoutCancellationException) {
        throw AssertionError("$description；当前服务状态=${GuardRuntime.state.value}", error)
    }

    private data class Fixture(
        val context: Context,
        val store: SecurityStore,
        val keyguard: KeyguardManager,
        val appPin: String,
        val devicePin: String,
    )
}
