package cn.lockscreen.hurry.core

/** 夜间守护的业务阶段，与 Activity 和服务生命周期无关。 */
enum class GuardPhase {
    DISARMED,
    WAITING_FOR_LOCK,
    ARMED,
    CHALLENGE,
    ALARM,
    VERIFIED,
}

/** 保存当前阶段及本次解锁唯一的单调时钟截止时间。 */
data class GuardState(
    val phase: GuardPhase = GuardPhase.DISARMED,
    val deadlineElapsedRealtimeMillis: Long? = null,
    val totalDurationMillis: Long = GuardEngine.CHALLENGE_DURATION_MILLIS,
    val pinLength: Int = GuardEngine.DEFAULT_PIN_LENGTH,
    val maxAttempts: Int = GuardEngine.DEFAULT_MAX_ATTEMPTS,
    val backgroundSeconds: Int = GuardEngine.DEFAULT_BACKGROUND_SECONDS,
    val inputStarted: Boolean = false,
    val failedAttempts: Int = 0,
    val backgroundDeadlineElapsedRealtimeMillis: Long? = null,
    val confirmationDurationMillis: Long = totalDurationMillis,
) {
    init {
        require(confirmationDurationMillis in GuardEngine.MIN_CONFIRMATION_SECONDS * 1_000L..GuardEngine.MAX_CONFIRMATION_SECONDS * 1_000L)
        require(confirmationDurationMillis % 1_000L == 0L)
        require(totalDurationMillis in confirmationDurationMillis..GuardEngine.MAX_TOTAL_DURATION_MILLIS)
        require(pinLength == 4 || pinLength == 6)
        require(maxAttempts in GuardEngine.MIN_MAX_ATTEMPTS..GuardEngine.MAX_MAX_ATTEMPTS)
        require(backgroundSeconds in GuardEngine.MIN_BACKGROUND_SECONDS..GuardEngine.MAX_BACKGROUND_SECONDS)
        require(failedAttempts in 0..maxAttempts)
        require(deadlineElapsedRealtimeMillis == null || deadlineElapsedRealtimeMillis >= 0)
        require(backgroundDeadlineElapsedRealtimeMillis == null || backgroundDeadlineElapsedRealtimeMillis >= 0)
        require(phase != GuardPhase.CHALLENGE || deadlineElapsedRealtimeMillis != null)
        require(
            deadlineElapsedRealtimeMillis == null ||
                phase == GuardPhase.CHALLENGE || phase == GuardPhase.ALARM,
        )
        require(!inputStarted || phase == GuardPhase.CHALLENGE || phase == GuardPhase.ALARM)
        require(backgroundDeadlineElapsedRealtimeMillis == null ||
            (deadlineElapsedRealtimeMillis != null && deadlineElapsedRealtimeMillis <= backgroundDeadlineElapsedRealtimeMillis))
        require(phase != GuardPhase.DISARMED || failedAttempts == 0)
        require(failedAttempts < maxAttempts || phase == GuardPhase.ALARM)
    }
}

/** 串行处理守护事件；调用方传入 SystemClock.elapsedRealtime()，无需轮询系统时间。 */
class GuardEngine(
    initialState: GuardState = GuardState(),
    private val durationMillis: Long = initialState.confirmationDurationMillis,
    pinLength: Int = initialState.pinLength,
    maxAttempts: Int = initialState.maxAttempts,
    backgroundSeconds: Int = initialState.backgroundSeconds,
) {
    var state: GuardState = initialState.copy(
        totalDurationMillis = if (initialState.inputStarted) maxOf(initialState.totalDurationMillis, durationMillis) else durationMillis,
        pinLength = pinLength, maxAttempts = maxAttempts, backgroundSeconds = backgroundSeconds,
        confirmationDurationMillis = durationMillis,
    )
        private set

    /** 开启守护后等待真正锁定，重复开启不会改变进行中的确认。 */
    fun arm(): GuardState = transition {
        if (phase == GuardPhase.DISARMED) copy(phase = GuardPhase.WAITING_FOR_LOCK) else this
    }

    /** 仅首次等待或本次验证通过后，真正锁定才能重新设防。 */
    fun deviceLocked(): GuardState = transition {
        when (phase) {
            GuardPhase.WAITING_FOR_LOCK, GuardPhase.VERIFIED -> copy(phase = GuardPhase.ARMED)
            else -> this
        }
    }

    /** 每次设防只创建一个六秒期限，重复解锁广播不延长确认时间。 */
    // 六秒为默认值；自定义时长在创建引擎时冻结，不随之后的设置变化。
    fun deviceUnlocked(nowElapsedRealtimeMillis: Long): GuardState {
        require(nowElapsedRealtimeMillis >= 0)
        return transition {
            if (phase == GuardPhase.ARMED) {
                copy(
                    phase = GuardPhase.CHALLENGE,
                    deadlineElapsedRealtimeMillis = Math.addExact(nowElapsedRealtimeMillis, durationMillis),
                    totalDurationMillis = durationMillis,
                )
            } else {
                this
            }
        }
    }

    /** 首次实际输入仅补足一次输入时间；已过期或后台期限绝不因输入而延后。 */
    fun firstInput(nowElapsedRealtimeMillis: Long): GuardState {
        tick(nowElapsedRealtimeMillis)
        return transition {
            if (phase != GuardPhase.CHALLENGE || inputStarted) return@transition this
            val previousDeadline = requireNotNull(deadlineElapsedRealtimeMillis)
            val inputMillis = if (pinLength == 6) SIX_DIGIT_INPUT_MILLIS else FOUR_DIGIT_INPUT_MILLIS
            val proposedDeadline = maxOf(previousDeadline, Math.addExact(nowElapsedRealtimeMillis, inputMillis))
            val deadline = if (backgroundDeadlineElapsedRealtimeMillis == null) proposedDeadline else previousDeadline
            copy(
                deadlineElapsedRealtimeMillis = deadline,
                totalDurationMillis = totalDurationMillis + (deadline - previousDeadline).coerceAtLeast(0L),
                inputStarted = true,
            )
        }
    }

    /** 验证中离开界面只会收紧期限，重复离开及返回都不能重置后台保护。 */
    fun leftVerification(nowElapsedRealtimeMillis: Long): GuardState {
        tick(nowElapsedRealtimeMillis)
        return transition {
            if (phase != GuardPhase.CHALLENGE) return@transition this
            val cap = minOf(
                requireNotNull(deadlineElapsedRealtimeMillis),
                Math.addExact(nowElapsedRealtimeMillis, backgroundSeconds * 1_000L),
            )
            copy(
                deadlineElapsedRealtimeMillis = cap,
                backgroundDeadlineElapsedRealtimeMillis = cap,
            )
        }
    }

    /** 达到截止时间即报警，切后台或重新锁屏不会取消这次确认。 */
    fun tick(nowElapsedRealtimeMillis: Long): GuardState {
        require(nowElapsedRealtimeMillis >= 0)
        return transition {
            if (phase == GuardPhase.CHALLENGE && nowElapsedRealtimeMillis >= requireNotNull(deadlineElapsedRealtimeMillis)) {
                copy(phase = GuardPhase.ALARM)
            } else {
                this
            }
        }
    }

    /** 完整 PIN 提交即收紧当前期限，让服务在异步校验期间也能按时报警。 */
    fun pinSubmitted(nowElapsedRealtimeMillis: Long): GuardState {
        tick(nowElapsedRealtimeMillis)
        return transition {
            if (phase == GuardPhase.CHALLENGE) withRetryDeadline(nowElapsedRealtimeMillis) else this
        }
    }

    /** 仅已通过安全存储校验的 PIN 可放行本次使用，错误输入不改变期限。 */
    // 完整提交先收紧重试期限，校验结果不能推迟已有期限。
    fun confirm(): GuardState = transition {
        if (phase == GuardPhase.CHALLENGE || phase == GuardPhase.ALARM) {
            copy(
                phase = GuardPhase.VERIFIED, deadlineElapsedRealtimeMillis = null,
                backgroundDeadlineElapsedRealtimeMillis = null, inputStarted = false, failedAttempts = 0,
                totalDurationMillis = durationMillis,
            )
        } else this
    }

    /** 从完整错误 PIN 的提交时刻限制重试时间，尝试关闭守护时输错也受同一期限保护。 */
    fun rejectPin(submittedAtElapsedRealtimeMillis: Long): GuardState {
        tick(submittedAtElapsedRealtimeMillis)
        return transition {
            if (phase == GuardPhase.DISARMED) return@transition this
            val failures = (failedAttempts + 1).coerceAtMost(maxAttempts)
            if (phase == GuardPhase.ALARM || failures == maxAttempts) {
                return@transition copy(phase = GuardPhase.ALARM, failedAttempts = failures)
            }
            copy(failedAttempts = failures).withRetryDeadline(submittedAtElapsedRealtimeMillis)
        }
    }

    /** 验证页与关闭守护的重试共用原始配置，已获得的更早期限始终优先。 */
    private fun GuardState.withRetryDeadline(submittedAt: Long): GuardState {
        val retryDeadline = Math.addExact(submittedAt, durationMillis)
        return copy(
            phase = GuardPhase.CHALLENGE,
            deadlineElapsedRealtimeMillis = minOf(deadlineElapsedRealtimeMillis ?: retryDeadline, retryDeadline),
            inputStarted = true,
        )
    }

    /** 结束整晚守护；调用方必须先完成独立 PIN 校验。 */
    fun disarm(): GuardState = transition {
        copy(
            phase = GuardPhase.DISARMED, deadlineElapsedRealtimeMillis = null,
            backgroundDeadlineElapsedRealtimeMillis = null, inputStarted = false, failedAttempts = 0,
            totalDurationMillis = durationMillis,
        )
    }

    private inline fun transition(change: GuardState.() -> GuardState): GuardState {
        state = state.change()
        return state
    }

    companion object {
        const val DEFAULT_CONFIRMATION_SECONDS = 6
        const val MIN_CONFIRMATION_SECONDS = 3
        const val MAX_CONFIRMATION_SECONDS = 30
        const val CHALLENGE_DURATION_MILLIS = DEFAULT_CONFIRMATION_SECONDS * 1_000L
        const val DEFAULT_PIN_LENGTH = 4
        const val DEFAULT_MAX_ATTEMPTS = 3
        const val MIN_MAX_ATTEMPTS = 1
        const val MAX_MAX_ATTEMPTS = 5
        const val DEFAULT_BACKGROUND_SECONDS = 5
        const val MIN_BACKGROUND_SECONDS = 3
        const val MAX_BACKGROUND_SECONDS = 30
        const val FOUR_DIGIT_INPUT_MILLIS = 10_000L
        const val SIX_DIGIT_INPUT_MILLIS = 15_000L
        const val MAX_TOTAL_DURATION_MILLIS = MAX_CONFIRMATION_SECONDS * 1_000L + SIX_DIGIT_INPUT_MILLIS
    }
}
