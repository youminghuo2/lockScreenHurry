package cn.lockscreen.hurry.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import cn.lockscreen.hurry.core.GuardPhase
import cn.lockscreen.hurry.core.GuardState
import java.io.File
import java.security.KeyStore
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SecurityStoreTest {
    private lateinit var preferences: DataStore<Preferences>
    private lateinit var store: SecurityStore
    private lateinit var scope: CoroutineScope
    private lateinit var file: File
    private lateinit var alias: String
    private var elapsedMillis = 10_000L
    private var wallMillis = 1_700_000_000_000L
    private var bootCount = 12
    private val clock = StoreClock({ elapsedMillis }, { wallMillis }, { bootCount })

    @Before
    fun setUp() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val suffix = UUID.randomUUID().toString()
        alias = "cn.lockscreen.hurry.test.$suffix"
        file = File(context.cacheDir, "security-store-$suffix.preferences_pb")
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        preferences = PreferenceDataStoreFactory.create(scope = scope, produceFile = { file })
        store = SecurityStore(preferences, alias, clock)
    }

    @After
    fun tearDown() {
        scope.cancel()
        KeyStore.getInstance("AndroidKeyStore").apply {
            load(null)
            deleteEntry(alias)
        }
        file.delete()
    }

    @Test
    fun leadingZeroPinUsesKeystoreVerifierAndCannotBeOverwritten(): Unit = runBlocking {
        store.createPin("0042")
        assertTrue(store.settings.first().pinSet)
        assertTrue(store.verifyPin("0042"))
        assertFalse(store.verifyPin("0420"))
        expectFailure<SecurityStorageException> { store.createPin("9999") }
        assertTrue(store.verifyPin("0042"))
        val values = preferences.data.first().asMap().values
        assertFalse(values.contains("0042"))
        assertTrue(KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.containsAlias(alias))
    }

    @Test
    fun changingPinNeedsOldPinAndReplacesSaltAtomically(): Unit = runBlocking {
        store.createPin("1234")
        val oldSalt = preferences.data.first()[stringPreferencesKey("pin_salt")]
        assertFalse(store.changePin("0000", "5678"))
        assertTrue(store.verifyPin("1234"))
        assertTrue(store.changePin("1234", "5678"))
        assertNotEquals(oldSalt, preferences.data.first()[stringPreferencesKey("pin_salt")])
        assertTrue(store.verifyPin("5678"))
        assertFalse(store.verifyPin("1234"))
    }

    @Test
    fun throttleSurvivesStoreRecreationAndResetsAfterValidPin(): Unit = runBlocking {
        store.createPin("1234")
        repeat(4) { assertFalse(store.verifyPin("0000")) }
        val recreated = SecurityStore(preferences, alias, clock)
        val failure = expectFailure<PinThrottledException> { recreated.verifyPin("1234") }
        assertEquals(1_000L, failure.retryAfterMillis)
        elapsedMillis += 1_000L
        wallMillis += 1_000L
        assertTrue(recreated.verifyPin("1234"))
        assertFalse(recreated.verifyPin("0000"))
        assertTrue(recreated.verifyPin("1234"))
    }

    @Test
    fun missingKeystoreKeyIsReportedAndDoesNotReplaceCredentials(): Unit = runBlocking {
        store.createPin("1234")
        val original = preferences.data.first()
        KeyStore.getInstance("AndroidKeyStore").apply { load(null); deleteEntry(alias) }
        expectFailure<SecurityStorageException> { store.verifyPin("1234") }
        assertEquals(original, preferences.data.first())
        expectFailure<SecurityStorageException> { store.createPin("9999") }
    }

    @Test
    fun incompleteCredentialIsReportedWithoutSilentReset(): Unit = runBlocking {
        store.createPin("1234")
        preferences.edit { it.remove(stringPreferencesKey("pin_salt")) }
        val damaged = preferences.data.first()
        expectFailure<SecurityStorageException> { store.settings.first() }
        expectFailure<SecurityStorageException> { store.createPin("9999") }
        assertEquals(damaged, preferences.data.first())
    }

    @Test
    fun themeChangePreservesGuardDeadlineAndDisarmClearsIt(): Unit = runBlocking {
        store.createPin("1234")
        val state = GuardState(GuardPhase.CHALLENGE, 16_000L)
        store.saveGuardState(state)
        store.setTheme(true)
        val saved = store.settings.first()
        assertEquals(true, saved.themeDark)
        assertTrue(saved.wasGuarding)
        assertEquals(state, saved.guardSnapshot?.toGuardState())
        assertEquals(bootCount, saved.guardSnapshot?.bootCount)
        store.markGuarding(false)
        assertFalse(store.settings.first().wasGuarding)
        assertEquals(GuardState(), store.settings.first().guardSnapshot?.toGuardState())
    }

    @Test
    fun wallClockChangeDoesNotBypassSameBootThrottle(): Unit = runBlocking {
        store.createPin("1234")
        repeat(4) { assertFalse(store.verifyPin("0000")) }
        wallMillis += 86_400_000L
        val failure = expectFailure<PinThrottledException> { store.verifyPin("1234") }
        assertEquals(1_000L, failure.retryAfterMillis)
    }

    @Test
    fun rebootWithUnknownBootCountDoesNotCauseUnboundedLockout(): Unit = runBlocking {
        bootCount = -1
        elapsedMillis = 10_000_000L
        store.createPin("1234")
        repeat(4) { assertFalse(store.verifyPin("0000")) }
        elapsedMillis = 100L
        val failure = expectFailure<PinThrottledException> { store.verifyPin("1234") }
        assertEquals(1_000L, failure.retryAfterMillis)
        elapsedMillis += 1_000L
        assertTrue(store.verifyPin("1234"))
    }

    @Test
    fun confirmationAndAlarmSoundSettingsRoundTripWithoutChangingPinOrSnapshot(): Unit = runBlocking {
        assertEquals(6, store.settings.first().confirmationSeconds)
        assertNull(store.settings.first().alarmSoundPath)
        assertNull(store.settings.first().alarmSoundName)
        store.createPin("0042")
        val challenge = GuardState(GuardPhase.CHALLENGE, 22_000L, 12_000L)
        store.saveGuardState(challenge)
        store.setConfirmationSeconds(30)
        val soundPath = File(file.parentFile, "night alarm.ogg").absolutePath
        store.setAlarmSound(soundPath, "我的报警音.ogg")
        val recreated = SecurityStore(preferences, alias, clock)
        val saved = recreated.settings.first()
        assertEquals(30, saved.confirmationSeconds)
        assertEquals(soundPath, saved.alarmSoundPath)
        assertEquals("我的报警音.ogg", saved.alarmSoundName)
        assertEquals(challenge, saved.guardSnapshot?.toGuardState())
        assertTrue(recreated.verifyPin("0042"))
        recreated.setConfirmationSeconds(3)
        recreated.resetAlarmSound()
        val reset = recreated.settings.first()
        assertEquals(3, reset.confirmationSeconds)
        assertNull(reset.alarmSoundPath)
        assertNull(reset.alarmSoundName)
        assertEquals(challenge, reset.guardSnapshot?.toGuardState())
    }

    @Test
    fun invalidSettingInputsDoNotReplaceSavedValues(): Unit = runBlocking {
        store.setConfirmationSeconds(12)
        val soundPath = File(file.parentFile, "alarm.ogg").absolutePath
        store.setAlarmSound(soundPath, "报警音")
        val original = preferences.data.first()
        for (seconds in listOf(-1, 0, 2, 31)) {
            expectFailure<IllegalArgumentException> { store.setConfirmationSeconds(seconds) }
        }
        expectFailure<IllegalArgumentException> { store.setAlarmSound("content://media/audio/1", "音频") }
        expectFailure<IllegalArgumentException> { store.setAlarmSound("alarm.ogg", "音频") }
        expectFailure<IllegalArgumentException> { store.setAlarmSound(soundPath, " ") }
        assertEquals(original, preferences.data.first())
    }

    @Test
    fun legacySnapshotWithoutDurationRetainsDefaultAndOriginalDeadline(): Unit = runBlocking {
        store.createPin("1234")
        val legacy = GuardState(GuardPhase.CHALLENGE, 16_000L)
        store.saveGuardState(legacy)
        preferences.edit {
            it.remove(longPreferencesKey("guard_total_duration_millis"))
            it.remove(intPreferencesKey("guard_snapshot_version"))
            it.remove(intPreferencesKey("guard_pin_length"))
            it.remove(intPreferencesKey("guard_max_attempts"))
            it.remove(intPreferencesKey("guard_background_seconds"))
            it.remove(booleanPreferencesKey("guard_input_started"))
            it.remove(intPreferencesKey("guard_failed_attempts"))
            it.remove(longPreferencesKey("guard_confirmation_duration_millis"))
        }
        assertEquals(legacy, SecurityStore(preferences, alias, clock).settings.first().guardSnapshot?.toGuardState())
    }

    @Test
    fun corruptSettingRangeAndIncompleteSoundAreReportedWithoutReset(): Unit = runBlocking {
        preferences.edit { it[intPreferencesKey("confirmation_seconds")] = 31 }
        val invalidDuration = preferences.data.first()
        expectFailure<SecurityStorageException> { store.settings.first() }
        assertEquals(invalidDuration, preferences.data.first())
        preferences.edit {
            it[intPreferencesKey("confirmation_seconds")] = 6
            it[stringPreferencesKey("alarm_sound_path")] = File(file.parentFile, "alarm.ogg").absolutePath
        }
        val incompleteSound = preferences.data.first()
        expectFailure<SecurityStorageException> { store.settings.first() }
        assertEquals(incompleteSound, preferences.data.first())
    }

    @Test
    fun sixDigitSelectionPersistsAndCreationRequiresMatchingLength(): Unit = runBlocking {
        val defaults = store.settings.first()
        assertEquals(4, defaults.pinLength)
        assertEquals(3, defaults.maxAttempts)
        assertEquals(5, defaults.backgroundSeconds)
        store.setPinLength(6)
        store.setMaxAttempts(5)
        store.setBackgroundSeconds(30)
        expectFailure<SecurityStorageException> { store.createPin("0042") }
        assertFalse(store.settings.first().pinSet)
        store.createPin("000042")
        val recreated = SecurityStore(preferences, alias, clock)
        assertTrue(recreated.verifyPin("000042"))
        assertFalse(recreated.verifyPin("0042"))
        val saved = recreated.settings.first()
        assertEquals(6, saved.pinLength)
        assertEquals(5, saved.maxAttempts)
        assertEquals(30, saved.backgroundSeconds)
        assertFalse(preferences.data.first().asMap().values.contains("000042"))
    }

    @Test
    fun changingLengthRequiresOldPinAndCommitsCredentialWithLength(): Unit = runBlocking {
        store.createPin("0042")
        val originalSalt = preferences.data.first()[stringPreferencesKey("pin_salt")]
        expectFailure<SecurityStorageException> { store.setPinLength(6) }
        assertFalse(store.changePin("9999", "000042"))
        assertEquals(4, store.settings.first().pinLength)
        assertEquals(originalSalt, preferences.data.first()[stringPreferencesKey("pin_salt")])
        assertTrue(store.verifyPin("0042"))
        assertTrue(store.changePin("0042", "000042"))
        assertEquals(6, store.settings.first().pinLength)
        assertNotEquals(originalSalt, preferences.data.first()[stringPreferencesKey("pin_salt")])
        assertFalse(store.verifyPin("0042"))
        assertTrue(store.verifyPin("000042"))
        assertTrue(store.changePin("000042", "0077"))
        assertEquals(4, store.settings.first().pinLength)
        assertTrue(store.verifyPin("0077"))
    }

    @Test
    fun legacyFourDigitCredentialWithoutLengthRemainsValidAndCanUpgrade(): Unit = runBlocking {
        store.createPin("0042")
        preferences.edit { it.remove(intPreferencesKey("pin_length")) }
        val legacy = preferences.data.first()
        val recreated = SecurityStore(preferences, alias, clock)
        assertEquals(4, recreated.settings.first().pinLength)
        assertEquals(legacy, preferences.data.first())
        assertTrue(recreated.verifyPin("0042"))
        assertTrue(recreated.changePin("0042", "000042"))
        assertEquals(6, recreated.settings.first().pinLength)
        assertTrue(recreated.verifyPin("000042"))
    }

    @Test
    fun extendedChallengePersistsRulesCapAndFailuresAcrossStoreRecreation(): Unit = runBlocking {
        store.setPinLength(6)
        store.createPin("000042")
        val challenge = GuardState(
            phase = GuardPhase.CHALLENGE,
            deadlineElapsedRealtimeMillis = 20_001L,
            totalDurationMillis = 17_001L,
            pinLength = 6, maxAttempts = 5, backgroundSeconds = 7,
            inputStarted = true, failedAttempts = 2,
            backgroundDeadlineElapsedRealtimeMillis = 20_001L,
            confirmationDurationMillis = 6_000L,
        )
        store.saveGuardState(challenge)
        store.setMaxAttempts(1)
        store.setBackgroundSeconds(3)
        store.setConfirmationSeconds(30)
        val saved = SecurityStore(preferences, alias, clock).settings.first()
        assertEquals(challenge, saved.guardSnapshot?.toGuardState())
        assertEquals(1, saved.maxAttempts)
        assertEquals(3, saved.backgroundSeconds)
        assertEquals(30, saved.confirmationSeconds)
    }

    @Test
    fun invalidRuleInputsAreRejectedWithoutChangingSettings(): Unit = runBlocking {
        store.setPinLength(6)
        store.setMaxAttempts(2)
        store.setBackgroundSeconds(9)
        val original = preferences.data.first()
        for (length in listOf(3, 5, 7)) expectFailure<IllegalArgumentException> { store.setPinLength(length) }
        for (attempts in listOf(0, 6)) expectFailure<IllegalArgumentException> { store.setMaxAttempts(attempts) }
        for (seconds in listOf(2, 31)) expectFailure<IllegalArgumentException> { store.setBackgroundSeconds(seconds) }
        assertEquals(original, preferences.data.first())
    }

    @Test
    fun partialModernSnapshotAndInvalidLengthFailClosed(): Unit = runBlocking {
        store.createPin("0042")
        store.saveGuardState(GuardState(GuardPhase.CHALLENGE, 16_000L))
        preferences.edit { it.remove(intPreferencesKey("guard_failed_attempts")) }
        val damaged = preferences.data.first()
        expectFailure<SecurityStorageException> { store.settings.first() }
        assertEquals(damaged, preferences.data.first())
        preferences.edit {
            it[intPreferencesKey("guard_failed_attempts")] = 0
            it[intPreferencesKey("pin_length")] = 5
        }
        expectFailure<SecurityStorageException> { store.settings.first() }
        expectFailure<SecurityStorageException> { store.verifyPin("0042") }
    }

    private suspend inline fun <reified T : Throwable> expectFailure(block: suspend () -> Unit): T {
        try {
            block()
        } catch (error: Throwable) {
            if (error is T) return error
            throw AssertionError("异常类型不符合预期", error)
        }
        throw AssertionError("预期操作失败，但操作成功")
    }
}
