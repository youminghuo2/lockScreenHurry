package cn.lockscreen.hurry.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PinPolicyTest {
    @Test
    fun acceptsLeadingZeroAndAllFourAsciiDigits() {
        assertTrue(PinPolicy.isValidPin("0000"))
        assertTrue(PinPolicy.isValidPin("0042"))
        assertTrue(PinPolicy.isValidPin("9876"))
        assertTrue(PinPolicy.isValidPin("000042"))
        assertTrue(PinPolicy.isValidPin("987654"))
    }

    @Test
    fun rejectsUnicodeDigitsWhitespaceAndOtherLengths() {
        listOf("", "123", "12345", "1234567", " 123", "123\n", "１２３４", "١٢٣٤", "12a4", "１２３４５６", "12a456").forEach {
            assertFalse(PinPolicy.isValidPin(it))
        }
    }

    @Test
    fun firstThreeMistakesDoNotBlockNormalEntry() {
        (0..3).forEach { assertEquals(0L, PinPolicy.delayAfterFailure(it)) }
    }

    @Test
    fun retryDelayIncreasesAndCapsAtThirtySeconds() {
        val expected = listOf(1_000L, 2_000L, 4_000L, 8_000L, 16_000L, 30_000L)
        expected.forEachIndexed { index, delay ->
            assertEquals(delay, PinPolicy.delayAfterFailure(index + 4))
        }
        assertEquals(30_000L, PinPolicy.delayAfterFailure(Int.MAX_VALUE))
    }
}
