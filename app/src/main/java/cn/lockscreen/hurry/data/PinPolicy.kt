package cn.lockscreen.hurry.data

/** 统一 PIN 格式和失败重试间隔，保留前导零且拒绝非 ASCII 数字。 */
internal object PinPolicy {
    const val MAX_DELAY_MILLIS = 30_000L

    fun isValidPin(pin: String): Boolean = (pin.length == 4 || pin.length == 6) && pin.all { it in '0'..'9' }

    /** 前三次输错不等待，随后逐步限制重试，避免影响正常的六秒输入。 */
    fun delayAfterFailure(failureCount: Int): Long = when {
        failureCount <= 3 -> 0L
        failureCount >= 9 -> MAX_DELAY_MILLIS
        else -> (1_000L shl (failureCount - 4)).coerceAtMost(MAX_DELAY_MILLIS)
    }
}
