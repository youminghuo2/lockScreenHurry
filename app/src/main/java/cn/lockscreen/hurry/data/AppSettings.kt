package cn.lockscreen.hurry.data

import cn.lockscreen.hurry.core.GuardEngine
import cn.lockscreen.hurry.core.GuardPhase
import cn.lockscreen.hurry.core.GuardState

/** 普通设置及上次守护记录；null 主题代表跟随系统。 */
data class AppSettings(
    val themeDark: Boolean? = null,
    val pinSet: Boolean = false,
    val wasGuarding: Boolean = false,
    val guardSnapshot: GuardSnapshot? = null,
    val confirmationSeconds: Int = GuardEngine.DEFAULT_CONFIRMATION_SECONDS,
    val alarmSoundPath: String? = null,
    val alarmSoundName: String? = null,
    val pinLength: Int = GuardEngine.DEFAULT_PIN_LENGTH,
    val maxAttempts: Int = GuardEngine.DEFAULT_MAX_ATTEMPTS,
    val backgroundSeconds: Int = GuardEngine.DEFAULT_BACKGROUND_SECONDS,
)

/** 单调时钟期限仅在同一次设备启动内有效，服务恢复时必须核对 bootCount。 */
data class GuardSnapshot(
    val phase: GuardPhase,
    val deadlineElapsedRealtimeMillis: Long?,
    val bootCount: Int,
    val totalDurationMillis: Long = GuardEngine.CHALLENGE_DURATION_MILLIS,
    val pinLength: Int = GuardEngine.DEFAULT_PIN_LENGTH,
    val maxAttempts: Int = GuardEngine.DEFAULT_MAX_ATTEMPTS,
    val backgroundSeconds: Int = GuardEngine.DEFAULT_BACKGROUND_SECONDS,
    val inputStarted: Boolean = false,
    val failedAttempts: Int = 0,
    val backgroundDeadlineElapsedRealtimeMillis: Long? = null,
    val confirmationDurationMillis: Long = totalDurationMillis,
) {
    fun toGuardState(): GuardState = GuardState(
        phase, deadlineElapsedRealtimeMillis, totalDurationMillis, pinLength, maxAttempts,
        backgroundSeconds, inputStarted, failedAttempts, backgroundDeadlineElapsedRealtimeMillis,
        confirmationDurationMillis,
    )
}

/** 安全存储无法读取或校验时交由界面报告，绝不默认清空已有凭据。 */
class SecurityStorageException(message: String, cause: Throwable? = null) :
    IllegalStateException(message, cause)

/** 连续失败后的剩余等待时间，供 PIN 页面显示明确反馈。 */
class PinThrottledException(val retryAfterMillis: Long) :
    IllegalStateException("尝试次数较多，请在 ${(retryAfterMillis + 999L) / 1_000L} 秒后重试")
