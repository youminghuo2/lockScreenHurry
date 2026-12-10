package cn.lockscreen.hurry.guard

import cn.lockscreen.hurry.core.GuardState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

data class RuntimeState(
    val running: Boolean = false,
    val guard: GuardState = GuardState(),
    val remainingMillis: Long = 6000L,
    val message: String? = null,
    val pinError: String? = null,
    val checking: Boolean = false,
    val starting: Boolean = false,
    val alarmSoundIssue: String? = null,
    val inputResetVersion: Long = 0L,
)

/** 仅暴露当前进程中的真实服务状态，不把持久标记当作正在守护。 */
object GuardRuntime {
    internal val mutable = MutableStateFlow(RuntimeState())
    val state = mutable.asStateFlow()
    internal var service: GuardService? = null

    /** 首次实际输入交给服务；界面重建、删除或返回都不能重新获得补时。 */
    fun onInputStarted() { service?.onInputStarted() }

    /** Activity 验证页离开前通知服务；仍可见的独立确认层不算离开。 */
    fun onVerificationLeft() { service?.onActivityVerificationLeft() }

    /** 用户主动离开本应用时收紧当前验证期限，即使悬浮窗口仍在交接焦点。 */
    fun onUserLeaveHint() { service?.onVerificationLeft() }

    fun confirm(pin: String) { service?.confirmPin(pin, false) }
    fun stopWithPin(pin: String) { service?.confirmPin(pin, true) }
}
