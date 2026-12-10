package cn.lockscreen.hurry.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class GuardEngineTest {
    @Test
    fun armWaitsForRealLockBeforeAcceptingUnlock() {
        val engine = GuardEngine()
        assertEquals(GuardPhase.WAITING_FOR_LOCK, engine.arm().phase)
        assertEquals(GuardPhase.WAITING_FOR_LOCK, engine.deviceUnlocked(100L).phase)
        assertEquals(GuardPhase.ARMED, engine.deviceLocked().phase)
        val challenge = engine.deviceUnlocked(1_000L)
        assertEquals(GuardPhase.CHALLENGE, challenge.phase)
        assertEquals(7_000L, challenge.deadlineElapsedRealtimeMillis)
    }

    @Test
    fun duplicateUnlockLockArmAndWrongPinDoNotExtendDeadline() {
        val engine = armedEngine()
        val original = engine.deviceUnlocked(10_000L)
        assertEquals(original, engine.deviceUnlocked(12_000L))
        assertEquals(original, engine.deviceLocked())
        assertEquals(original, engine.arm())
        assertEquals(original.copy(failedAttempts = 1, inputStarted = true), engine.rejectPin(12_500L))
        assertEquals(GuardPhase.ALARM, engine.tick(16_000L).phase)
        assertEquals(16_000L, engine.state.deadlineElapsedRealtimeMillis)
    }

    @Test
    fun alarmBeginsAtDeadlineAndNotOneMillisecondEarlier() {
        val engine = armedEngine()
        engine.deviceUnlocked(0L)
        assertEquals(GuardPhase.CHALLENGE, engine.tick(5_999L).phase)
        assertEquals(GuardPhase.ALARM, engine.tick(6_000L).phase)
        assertEquals(GuardPhase.ALARM, engine.tick(60_000L).phase)
    }

    @Test
    fun delayedTickStillAlarmsAfterBackgroundInterval() {
        val engine = armedEngine()
        engine.deviceUnlocked(1_000L)
        assertEquals(GuardPhase.ALARM, engine.tick(90_000L).phase)
    }

    @Test
    fun reconstructingEngineKeepsOriginalDeadline() {
        val engine = armedEngine()
        val snapshot = engine.deviceUnlocked(20_000L)
        val restored = GuardEngine(snapshot)
        restored.deviceUnlocked(25_000L)
        restored.deviceLocked()
        assertEquals(26_000L, restored.state.deadlineElapsedRealtimeMillis)
        assertEquals(GuardPhase.ALARM, restored.tick(26_000L).phase)
    }

    @Test
    fun correctPinAllowsOnlyCurrentUnlockedSession() {
        val engine = armedEngine()
        engine.deviceUnlocked(1_000L)
        assertEquals(GuardPhase.VERIFIED, engine.confirm().phase)
        assertNull(engine.state.deadlineElapsedRealtimeMillis)
        assertEquals(GuardPhase.VERIFIED, engine.tick(100_000L).phase)
        assertEquals(GuardPhase.VERIFIED, engine.deviceUnlocked(100_000L).phase)
        assertEquals(GuardPhase.ARMED, engine.deviceLocked().phase)
        assertEquals(106_000L, engine.deviceUnlocked(100_000L).deadlineElapsedRealtimeMillis)
    }

    @Test
    fun alarmSurvivesLockAndOnlyValidPinConfirmsSession() {
        val engine = armedEngine()
        engine.deviceUnlocked(0L)
        val alarm = engine.tick(6_000L)
        assertEquals(alarm, engine.deviceLocked())
        assertEquals(alarm, engine.deviceUnlocked(10_000L))
        assertEquals(alarm.copy(failedAttempts = 1), engine.rejectPin(10_000L))
        assertEquals(GuardPhase.VERIFIED, engine.confirm().phase)
    }

    @Test
    fun pinConfirmationCannotChangeUnrelatedGuardStages() {
        val engine = GuardEngine()
        assertEquals(GuardPhase.DISARMED, engine.confirm().phase)
        engine.arm()
        assertEquals(GuardPhase.WAITING_FOR_LOCK, engine.confirm().phase)
        engine.deviceLocked()
        assertEquals(GuardPhase.ARMED, engine.confirm().phase)
    }

    @Test
    fun disarmClearsDeadlineAndIgnoresLaterDeviceEvents() {
        val engine = armedEngine()
        engine.deviceUnlocked(0L)
        assertEquals(GuardState(), engine.disarm())
        assertEquals(GuardState(), engine.tick(20_000L))
        assertEquals(GuardState(), engine.deviceLocked())
        assertEquals(GuardState(), engine.deviceUnlocked(30_000L))
    }

    @Test(expected = IllegalArgumentException::class)
    fun challengeCannotExistWithoutDeadline() {
        GuardState(GuardPhase.CHALLENGE)
    }

    @Test
    fun customDurationBoundsCreateExactDeadlinesAndRemainFrozen() {
        for (duration in listOf(3_000L, 30_000L)) {
            val engine = GuardEngine(durationMillis = duration).apply { arm(); deviceLocked() }
            val challenge = engine.deviceUnlocked(1_000L)
            assertEquals(duration, challenge.totalDurationMillis)
            assertEquals(1_000L + duration, challenge.deadlineElapsedRealtimeMillis)
            assertEquals(challenge, engine.deviceUnlocked(2_000L))
            assertEquals(challenge, engine.deviceLocked())
            assertEquals(challenge, engine.arm())
            assertEquals(challenge.copy(failedAttempts = 1, inputStarted = true), engine.rejectPin(2_500L))
            assertEquals(GuardPhase.CHALLENGE, engine.tick(999L + duration).phase)
            assertEquals(GuardPhase.ALARM, engine.tick(1_000L + duration).phase)
            assertEquals(duration, engine.confirm().totalDurationMillis)
            engine.deviceLocked()
            assertEquals(100_000L + duration, engine.deviceUnlocked(100_000L).deadlineElapsedRealtimeMillis)
            assertEquals(duration, engine.disarm().totalDurationMillis)
        }
    }

    @Test
    fun reconstructingCustomDurationKeepsDeadlineAndNextChallengeDuration() {
        val engine = GuardEngine(durationMillis = 12_000L).apply { arm(); deviceLocked() }
        val original = engine.deviceUnlocked(20_000L)
        val restored = GuardEngine(original)
        assertEquals(original, restored.deviceUnlocked(25_000L))
        assertEquals(original, restored.deviceLocked())
        assertEquals(GuardPhase.ALARM, restored.tick(32_000L).phase)
        restored.confirm()
        restored.deviceLocked()
        assertEquals(52_000L, restored.deviceUnlocked(40_000L).deadlineElapsedRealtimeMillis)
        assertEquals(12_000L, restored.state.totalDurationMillis)
    }

    @Test
    fun durationRejectsOutOfRangeAndFractionalSeconds() {
        for (duration in listOf(0L, 2_000L, 3_001L, 30_001L, 31_000L)) {
            assertThrows(IllegalArgumentException::class.java) { GuardEngine(durationMillis = duration) }
            assertThrows(IllegalArgumentException::class.java) { GuardState(totalDurationMillis = duration) }
        }
    }

    @Test
    fun firstInputAddsOneFixedWindowAndKeepsOriginalConfiguration() {
        val engine = armedEngine()
        engine.deviceUnlocked(1_000L)
        val first = engine.firstInput(6_999L)
        assertEquals(16_999L, first.deadlineElapsedRealtimeMillis)
        assertEquals(15_999L, first.totalDurationMillis)
        assertEquals(6_000L, first.confirmationDurationMillis)
        assertTrue(first.inputStarted)
        assertEquals(first, engine.firstInput(8_000L))
        assertEquals(first, engine.deviceUnlocked(10_000L))
        assertEquals(first.copy(failedAttempts = 1), engine.rejectPin(11_000L))
        assertEquals(GuardPhase.ALARM, engine.tick(16_999L).phase)
    }

    @Test
    fun sixDigitPinReceivesFifteenSecondsWithoutShorteningLongerInitialWindow() {
        val engine = GuardEngine(pinLength = 6).apply { arm(); deviceLocked(); deviceUnlocked(0L) }
        assertEquals(20_000L, engine.firstInput(5_000L).deadlineElapsedRealtimeMillis)
        val longer = GuardEngine(durationMillis = 30_000L, pinLength = 6).apply { arm(); deviceLocked(); deviceUnlocked(0L) }
        assertEquals(30_000L, longer.firstInput(1_000L).deadlineElapsedRealtimeMillis)
        assertEquals(30_000L, longer.state.totalDurationMillis)
    }

    @Test
    fun inputAtOrAfterDeadlineCannotResurrectChallenge() {
        for (now in listOf(6_000L, 20_000L)) {
            val engine = armedEngine().apply { deviceUnlocked(0L) }
            assertEquals(GuardPhase.ALARM, engine.firstInput(now).phase)
            assertEquals(6_000L, engine.state.deadlineElapsedRealtimeMillis)
            assertEquals(false, engine.state.inputStarted)
        }
    }

    @Test
    fun backgroundAfterInputCapsDeadlineAndRepeatingExitNeverExtendsIt() {
        val engine = armedEngine().apply { deviceUnlocked(0L); firstInput(1_000L) }
        val background = engine.leftVerification(2_000L)
        assertEquals(7_000L, background.deadlineElapsedRealtimeMillis)
        assertEquals(7_000L, background.backgroundDeadlineElapsedRealtimeMillis)
        assertEquals(11_000L, background.totalDurationMillis)
        assertEquals(background, engine.leftVerification(3_000L))
        assertEquals(background, engine.firstInput(4_000L))
        assertEquals(background, engine.deviceUnlocked(4_500L))
        assertEquals(GuardPhase.ALARM, engine.tick(7_000L).phase)
    }

    @Test
    fun firstInputAfterBackgroundCannotCrossExistingCap() {
        val engine = armedEngine().apply { deviceUnlocked(0L) }
        engine.leftVerification(500L)
        val first = engine.firstInput(1_000L)
        assertEquals(5_500L, first.deadlineElapsedRealtimeMillis)
        assertEquals(5_500L, first.backgroundDeadlineElapsedRealtimeMillis)
        assertTrue(first.inputStarted)
        assertEquals(GuardPhase.ALARM, engine.tick(5_500L).phase)
    }

    @Test
    fun firstDigitAfterLateHomeKeepsOriginalDeadlineIncludingOlderSnapshots() {
        val engine = armedEngine().apply { deviceUnlocked(0L); leftVerification(5_000L) }
        assertEquals(6_000L, engine.firstInput(5_500L).deadlineElapsedRealtimeMillis)
        assertEquals(GuardPhase.ALARM, engine.tick(6_000L).phase)

        val oldSnapshot = GuardState(GuardPhase.CHALLENGE, deadlineElapsedRealtimeMillis = 6_000L,
            backgroundDeadlineElapsedRealtimeMillis = 10_000L)
        assertEquals(6_000L, GuardEngine(oldSnapshot).firstInput(5_500L).deadlineElapsedRealtimeMillis)
    }

    @Test
    fun backgroundCannotReplaceEarlierChallengeDeadlineOrDelayExpiredAlarm() {
        val engine = armedEngine().apply { deviceUnlocked(0L) }
        assertEquals(6_000L, engine.leftVerification(5_000L).deadlineElapsedRealtimeMillis)
        assertEquals(GuardPhase.ALARM, engine.leftVerification(6_000L).phase)
        assertEquals(GuardPhase.ALARM, engine.tick(1_000L).phase)
    }

    @Test
    fun customBackgroundWindowRemainsFrozenAndUsesEarlierDeadline() {
        val engine = GuardEngine(backgroundSeconds = 3, pinLength = 6).apply {
            arm(); deviceLocked(); deviceUnlocked(0L); firstInput(1_000L)
        }
        assertEquals(5_000L, engine.leftVerification(2_000L).deadlineElapsedRealtimeMillis)
        val longer = GuardEngine(backgroundSeconds = 30).apply { arm(); deviceLocked(); deviceUnlocked(0L) }
        assertEquals(6_000L, longer.leftVerification(0L).deadlineElapsedRealtimeMillis)
    }

    @Test
    fun wrongPinAlarmsExactlyAtConfiguredAttemptLimit() {
        for (limit in 1..5) {
            val engine = GuardEngine(maxAttempts = limit).apply { arm(); deviceLocked(); deviceUnlocked(0L) }
            repeat(limit - 1) { attempt ->
                assertEquals(GuardPhase.CHALLENGE, engine.rejectPin(100L + attempt).phase)
                assertEquals(attempt + 1, engine.state.failedAttempts)
            }
            assertEquals(GuardPhase.ALARM, engine.rejectPin(400L).phase)
            repeat(2) { assertEquals(limit, engine.rejectPin(500L).failedAttempts) }
            assertEquals(6_000L, engine.state.deadlineElapsedRealtimeMillis)
        }
    }

    @Test
    fun wrongPinCapsExtendedInputTimeAndNeitherHomeNorRetryRestartsIt() {
        val engine = GuardEngine(pinLength = 6).apply { arm(); deviceLocked(); deviceUnlocked(0L) }
        assertEquals(16_000L, engine.firstInput(1_000L).deadlineElapsedRealtimeMillis)
        assertEquals(8_000L, engine.rejectPin(2_000L).deadlineElapsedRealtimeMillis)
        engine.leftVerification(4_000L)
        engine.deviceLocked()
        engine.deviceUnlocked(5_000L)
        engine.firstInput(5_100L)
        assertEquals(8_000L, engine.rejectPin(5_500L).deadlineElapsedRealtimeMillis)
        assertEquals(GuardPhase.CHALLENGE, engine.tick(7_999L).phase)
        assertEquals(GuardPhase.ALARM, engine.tick(8_000L).phase)
    }

    @Test
    fun slowPinCheckCannotPostponeAlarmPastSubmissionDeadline() {
        val engine = armedEngine().apply { deviceUnlocked(0L); firstInput(1_000L) }
        assertEquals(8_000L, engine.pinSubmitted(2_000L).deadlineElapsedRealtimeMillis)
        assertEquals(GuardPhase.ALARM, engine.tick(8_000L).phase)
        assertEquals(GuardPhase.ALARM, engine.rejectPin(2_000L).phase)
    }

    @Test
    fun wrongStopPinStartsConfiguredDeadlineBeforeFirstLock() {
        val engine = GuardEngine(durationMillis = 3_000L).apply { arm() }
        assertEquals(4_200L, engine.rejectPin(1_200L).deadlineElapsedRealtimeMillis)
        assertEquals(4_200L, engine.firstInput(1_800L).deadlineElapsedRealtimeMillis)
        assertEquals(GuardPhase.ALARM, engine.tick(4_200L).phase)
    }

    @Test
    fun closingDialogAndRelockingCannotClearWrongDisarmAttempts() {
        val engine = armedEngine().apply { deviceUnlocked(0L); confirm() }
        assertEquals(GuardPhase.CHALLENGE, engine.rejectPin(50L).phase)
        assertEquals(1, engine.state.failedAttempts)
        // 取消关闭对话框没有业务事件；重新打开也不能借此清除失败记录。
        engine.arm()
        engine.rejectPin(80L)
        engine.deviceLocked()
        engine.deviceUnlocked(100L)
        assertEquals(2, engine.state.failedAttempts)
        assertEquals(GuardPhase.ALARM, engine.rejectPin(100L).phase)
        assertEquals(0, engine.confirm().failedAttempts)
        assertEquals(GuardPhase.DISARMED, engine.disarm().phase)
        assertEquals(0, engine.state.failedAttempts)
    }

    @Test
    fun incorrectDisarmPinCanAlarmBeforeFirstLockAndAfterVerification() {
        for (phase in listOf(GuardPhase.WAITING_FOR_LOCK, GuardPhase.ARMED, GuardPhase.VERIFIED)) {
            val engine = GuardEngine(GuardState(phase = phase), maxAttempts = 1)
            assertEquals(GuardPhase.ALARM, engine.rejectPin(0L).phase)
            assertNull(engine.state.deadlineElapsedRealtimeMillis)
            assertEquals(GuardPhase.VERIFIED, engine.confirm().phase)
        }
        assertEquals(GuardState(), GuardEngine().rejectPin(0L))
    }

    @Test
    fun restoredInputSnapshotKeepsCapAndResetsNextUnlockToInitialTime() {
        val engine = armedEngine().apply { deviceUnlocked(1_000L); firstInput(6_500L); leftVerification(7_000L); rejectPin(7_500L) }
        val snapshot = engine.state
        val restored = GuardEngine(snapshot)
        assertEquals(snapshot, restored.state)
        assertEquals(snapshot, restored.firstInput(8_000L))
        assertEquals(snapshot, restored.leftVerification(9_000L))
        restored.confirm()
        restored.deviceLocked()
        assertEquals(26_000L, restored.deviceUnlocked(20_000L).deadlineElapsedRealtimeMillis)
        assertEquals(6_000L, restored.state.totalDurationMillis)
        assertEquals(0, restored.state.failedAttempts)
        assertNull(restored.state.backgroundDeadlineElapsedRealtimeMillis)
    }

    @Test
    fun invalidRulesAndInconsistentSnapshotAreRejected() {
        for (length in listOf(0, 3, 5, 7)) assertThrows(IllegalArgumentException::class.java) { GuardEngine(pinLength = length) }
        for (limit in listOf(0, 6)) assertThrows(IllegalArgumentException::class.java) { GuardEngine(maxAttempts = limit) }
        for (seconds in listOf(2, 31)) assertThrows(IllegalArgumentException::class.java) { GuardEngine(backgroundSeconds = seconds) }
        assertThrows(IllegalArgumentException::class.java) {
            GuardState(GuardPhase.CHALLENGE, 6_000L, backgroundDeadlineElapsedRealtimeMillis = 5_000L)
        }
        assertThrows(IllegalArgumentException::class.java) { GuardState(failedAttempts = 1) }
        assertThrows(IllegalArgumentException::class.java) { GuardState(GuardPhase.VERIFIED, failedAttempts = 3) }
    }

    private fun armedEngine(): GuardEngine = GuardEngine().apply {
        arm()
        deviceLocked()
    }
}
