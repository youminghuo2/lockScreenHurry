package cn.lockscreen.hurry.ui

import android.graphics.Bitmap
import android.graphics.Rect
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import cn.lockscreen.hurry.MainActivity
import cn.lockscreen.hurry.core.GuardPhase
import cn.lockscreen.hurry.core.GuardState
import cn.lockscreen.hurry.guard.RuntimeState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** 使用公开无障碍动作验证键盘，避开 Espresso 在 Android 17 上的隐藏 API 反射。 */
@RunWith(AndroidJUnit4::class)
class NightGuardUiTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val automation get() = instrumentation.uiAutomation

    @Test
    fun fourthDigitSubmitsOnceAndClearsInputEvenWhenErrorRepeats() {
        val submitted = CopyOnWriteArrayList<String>()
        val firstSubmission = CountDownLatch(1)
        val bothSubmissions = CountDownLatch(2)
        val error = mutableStateOf<String?>(null)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    NightGuardTheme(dark = false) {
                        PinScreen("确认是你", "输入专用 PIN", PinMode.STOP, error = error.value,
                            onSubmit = {
                                submitted += it
                                error.value = "PIN 不正确"
                                firstSubmission.countDown()
                                bothSubmissions.countDown()
                            })
                    }
                }
            }
            awaitNode("已输入 0 位 PIN，共 4 位")
            enterDigits("268")
            awaitNode("已输入 3 位 PIN，共 4 位")
            assertEquals(emptyList<String>(), submitted.toList())
            enterDigits("4")
            awaitLatch("第四位应立即提交", firstSubmission)
            awaitNode("已输入 0 位 PIN，共 4 位")
            assertEquals(listOf("2684"), submitted.toList())
            enterDigits("7")
            awaitCondition("开始重试后应清除上次的错误提示") { findNode("PIN 不正确") == null }
            enterDigits("295")
            awaitLatch("相同错误仍可重新输入并提交", bothSubmissions)
            awaitNode("已输入 0 位 PIN，共 4 位")
            assertEquals(listOf("2684", "7295"), submitted.toList())
        }
    }

    @Test
    fun partialPinSurvivesAlarmButLeavingVerificationClearsIt() {
        val runtime = mutableStateOf(RuntimeState(running = true,
            guard = GuardState(GuardPhase.CHALLENGE, deadlineElapsedRealtimeMillis = 6_000L)))
        val submitted = CopyOnWriteArrayList<String>()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    NightGuardTheme(false) { GuardChallengeScreen(runtime.value, {}, { submitted += it }) }
                }
            }
            enterDigits("26")
            scenario.onActivity { runtime.value = runtime.value.copy(guard = runtime.value.guard.copy(phase = GuardPhase.ALARM)) }
            awaitNode("正在报警")
            awaitNode("已输入 2 位 PIN，共 4 位")
            scenario.onActivity { runtime.value = runtime.value.copy(inputResetVersion = 1L) }
            awaitNode("已输入 0 位 PIN，共 4 位")
            assertTrue(submitted.isEmpty())
            enterDigits("7295")
            assertEquals(listOf("7295"), submitted.toList())
        }
    }

    @Test
    fun themeTransitionPreservesPartialInputWithoutSubmitting() {
        val dark = mutableStateOf(false)
        val submitted = CopyOnWriteArrayList<String>()
        val themeApplied = CountDownLatch(1)
        val submission = CountDownLatch(1)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    NightGuardTheme(dark = dark.value) {
                        SideEffect { if (dark.value) themeApplied.countDown() }
                        PinScreen("确认是你", "输入专用 PIN", PinMode.CHALLENGE,
                            onSubmit = { submitted += it; submission.countDown() })
                    }
                }
            }
            awaitNode("已输入 0 位 PIN，共 4 位")
            enterDigits("26")
            awaitNode("已输入 2 位 PIN，共 4 位")
            scenario.onActivity { dark.value = true }
            awaitLatch("深色主题应完成组合", themeApplied)
            awaitNode("已输入 2 位 PIN，共 4 位")
            assertEquals(emptyList<String>(), submitted.toList())
            enterDigits("84")
            awaitLatch("主题切换后继续输入应提交同一个 PIN", submission)
            assertEquals(listOf("2684"), submitted.toList())
        }
    }

    @Test
    fun cancelDoesNotSubmitAndReopeningHasNoPartialPin() {
        val visible = mutableStateOf(true)
        val submitted = CopyOnWriteArrayList<String>()
        val cancelled = CountDownLatch(1)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    NightGuardTheme(dark = false) {
                        if (visible.value) {
                            PinScreen("关闭守护", "输入专用 PIN", PinMode.STOP,
                                onSubmit = { submitted += it },
                                onCancel = { visible.value = false; cancelled.countDown() })
                        }
                    }
                }
            }
            awaitNode("已输入 0 位 PIN，共 4 位")
            enterDigits("26")
            awaitNode("已输入 2 位 PIN，共 4 位")
            clickNode("取消")
            awaitLatch("取消应回调", cancelled)
            awaitCondition("取消后应移除 PIN 页面") { findNode("取消") == null }
            assertEquals(emptyList<String>(), submitted.toList())
            scenario.onActivity { visible.value = true }
            awaitNode("已输入 0 位 PIN，共 4 位")
            assertEquals(emptyList<String>(), submitted.toList())
        }
    }

    @Test
    fun sixDigitsSubmitOnlyAtSixthAndFirstInputNotifiesOnce() {
        val submitted = CopyOnWriteArrayList<String>()
        val starts = CopyOnWriteArrayList<Unit>()
        val submission = CountDownLatch(1)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    NightGuardTheme(dark = true) {
                        PinScreen("确认是你", "输入六位 PIN", PinMode.CHALLENGE, pinLength = 6,
                            onInputStarted = { starts += Unit },
                            onSubmit = { submitted += it; submission.countDown() })
                    }
                }
            }
            awaitNode("已输入 0 位 PIN，共 6 位")
            enterDigits("2684", 6)
            assertEquals(emptyList<String>(), submitted.toList())
            assertEquals(1, starts.size)
            enterDigits("91", 6)
            awaitLatch("第六位应提交完整 PIN", submission)
            assertEquals(listOf("268491"), submitted.toList())
            assertEquals(1, starts.size)
        }
    }

    @Test
    fun leftThemeControlAndSettingsSheetExposeUpdatedChoices() {
        val state = mutableStateOf(HomeUiState(dark = false, pinSet = true, phase = GuardPhase.DISARMED, pendingSetup = emptyList()))
        val open = mutableStateOf(false)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    NightGuardTheme(state.value.dark) {
                        HomeScreen(state.value.copy(motionEnabled = !open.value),
                            onThemeToggle = { state.value = state.value.copy(dark = !state.value.dark) },
                            onStart = {}, onStop = {}, onSetupPin = {}, onPermissions = {}, onPreviewAlarm = {},
                            onOpenSettings = { open.value = true }, onOpenSound = {})
                        if (open.value) GuardSettingsSheet(state.value, tab = SettingsTab.RULES, onTabChange = {},
                            onChangePinLength = { state.value = state.value.copy(pinLength = it) },
                            onChangeAttempts = { state.value = state.value.copy(maxAttempts = it) },
                            onChangeSeconds = {}, onChangeBackground = {}, onPickSound = {}, onPreviewSound = {},
                            onResetSound = {}, onChangePin = {}, onPermissions = {}, onDismiss = { open.value = false })
                    }
                }
            }
            clickNode("切换深色外观")
            awaitNode("切换浅色外观")
            clickNode("设置")
            awaitNode("守护设置")
            clickNode("6 位")
            awaitCondition("六位选择应更新") { state.value.pinLength == 6 }
            clickNode("5")
            awaitCondition("失败次数应更新") { state.value.maxAttempts == 5 }
            clickNode("关闭设置")
            awaitNode("6 位 PIN")
            assertTrue("顶部不显示旧品牌文字", findNode("夜守") == null)
        }
    }

    @Test
    fun savingLightSettingsKeepsControlPositionsAndPixels() = assertSavingKeepsControlsStable(false)

    @Test
    fun savingDarkSettingsKeepsControlPositionsAndPixels() = assertSavingKeepsControlsStable(true)

    /** 固定保存中的真实 UI 状态，检查未改动控件的位置、像素及禁用语义。 */
    private fun assertSavingKeepsControlsStable(dark: Boolean) {
        val state = mutableStateOf(HomeUiState(dark = dark, pinSet = true, phase = GuardPhase.DISARMED, pendingSetup = emptyList()))
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    NightGuardTheme(dark) {
                        GuardSettingsSheet(state.value, tab = SettingsTab.RULES, onTabChange = {},
                            onChangePinLength = {}, onChangeAttempts = {}, onChangeSeconds = {},
                            onChangeBackground = {}, onPickSound = {}, onPreviewSound = {},
                            onResetSound = {}, onChangePin = {}, onPermissions = {}, onDismiss = {})
                    }
                }
            }
            awaitNode("6 位")
            val labels = listOf("6 位", "开始输入时间，3 到 30 秒")
            // 入场动画实际稳定后再比较；保存状态由测试显式持有，不靠恰好抓到一帧。
            awaitStableControlBounds(labels)
            val beforeBounds = labels.associateWith(::controlBounds)
            val before = requireNotNull(automation.takeScreenshot())
            try {
                scenario.onActivity { state.value = state.value.copy(configurationBusy = true) }
                awaitCondition("保存期间仍应阻止重复操作") { findNode("6 位")?.let(::clickableParent)?.isEnabled == false }
                awaitStableControlBounds(labels)
                val during = requireNotNull(automation.takeScreenshot())
                try {
                    labels.forEach { label ->
                        val bounds = requireNotNull(beforeBounds[label])
                        assertEquals("保存不能移动控件：$label", bounds, controlBounds(label))
                        val oldCrop = Bitmap.createBitmap(before, bounds.left, bounds.top, bounds.width(), bounds.height())
                        val busyCrop = Bitmap.createBitmap(during, bounds.left, bounds.top, bounds.width(), bounds.height())
                        try { assertTrue("保存不能使未改动控件变淡：$label", oldCrop.sameAs(busyCrop)) }
                        finally { oldCrop.recycle(); busyCrop.recycle() }
                    }
                    assertFalse(requireNotNull(clickableParent(requireNotNull(findNode("6 位")))).isEnabled)
                } finally { during.recycle() }
                scenario.onActivity { state.value = state.value.copy(configurationBusy = false) }
                awaitCondition("保存完成后恢复操作") { findNode("6 位")?.let(::clickableParent)?.isEnabled == true }
                labels.forEach { assertEquals(beforeBounds[it], controlBounds(it)) }
            } finally { before.recycle() }
        }
    }

    /** 等待可见几何连续稳定，避免设备负载改变入场动画时长而产生误报。 */
    private fun awaitStableControlBounds(labels: List<String>) {
        var previous = emptyMap<String, Rect>()
        var stableSince = SystemClock.uptimeMillis()
        awaitCondition("面板入场动画应结束") {
            val current = labels.associateWith(::controlBounds)
            if (current != previous) {
                previous = current
                stableSince = SystemClock.uptimeMillis()
            }
            SystemClock.uptimeMillis() - stableSince >= 600L
        }
    }

    /** 获取整个交互控件的可见范围，覆盖玻璃底色而不只比较文本。 */
    private fun controlBounds(label: String): Rect {
        // graphicsLayer 的位移不会每帧使无障碍缓存失效，读坐标前清除旧动画帧。
        automation.clearCache()
        val node = requireNotNull(findNode(label))
        return Rect().also { (clickableParent(node) ?: node).getBoundsInScreen(it) }
    }

    private fun clickableParent(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var current: AccessibilityNodeInfo? = node
        while (current != null && !current.isClickable) current = current.parent
        return current
    }

    /** 通过系统无障碍点击真实数字键，不直接调用组件事件或反射输入系统。 */
    private fun enterDigits(digits: String, length: Int = 4) {
        digits.forEach { digit ->
            var before = 0
            awaitCondition("输入前应存在稳定的 PIN 位数") {
                val count = (0 until length).firstOrNull { findNode("已输入 $it 位 PIN，共 $length 位") != null }
                if (count == null) false else { before = count; true }
            }
            clickNode(digit.toString())
            // 等待语义树反映本次输入，避免下一次点击抢在重组更新回调之前。
            awaitNode("已输入 ${(before + 1) % length} 位 PIN，共 $length 位")
        }
    }

    /** 等待目标出现后向当前可用的点击节点或其可点击父节点分发公开动作。 */
    private fun clickNode(label: String) {
        awaitCondition("未找到可点击节点：$label") {
            val node = findNode(label) ?: return@awaitCondition false
            if (!node.isVisibleToUser) {
                node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SHOW_ON_SCREEN.id)
                return@awaitCondition false
            }
            var clickable: AccessibilityNodeInfo? = node
            while (clickable != null && !clickable.isClickable) clickable = clickable.parent
            clickable?.takeIf { it.isEnabled }?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
        }
    }

    /** 使用文本或内容描述匹配公开语义，支持 Compose 合并后的可点击容器。 */
    private fun findNode(label: String): AccessibilityNodeInfo? {
        fun visit(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
            if (node.text?.toString() == label || node.contentDescription?.toString() == label) return node
            for (index in 0 until node.childCount) {
                val child = node.getChild(index) ?: continue
                visit(child)?.let { return it }
            }
            return null
        }
        return automation.rootInActiveWindow?.let(::visit)
    }

    private fun awaitNode(label: String) {
        awaitCondition("未出现节点：$label") { findNode(label) != null }
    }

    /** 用回调确认业务事件，超时属于失败，不以固定等待推测结果。 */
    private fun awaitLatch(message: String, latch: CountDownLatch) {
        assertTrue(message, latch.await(5, TimeUnit.SECONDS))
    }

    /** 优先响应无障碍树事件；短有界等待仅补偿没有事件的窗口切换。 */
    private fun awaitCondition(message: String, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 5_000L
        try {
            while (true) {
                val changed = CountDownLatch(1)
                automation.setOnAccessibilityEventListener { changed.countDown() }
                instrumentation.waitForIdleSync()
                if (condition()) return
                val remaining = deadline - SystemClock.uptimeMillis()
                assertTrue(message, remaining > 0L)
                changed.await(minOf(remaining, 200L), TimeUnit.MILLISECONDS)
            }
        } finally {
            automation.setOnAccessibilityEventListener(null)
        }
    }
}
