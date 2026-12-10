package cn.lockscreen.hurry.data

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import cn.lockscreen.hurry.core.GuardEngine
import cn.lockscreen.hurry.core.GuardPhase
import cn.lockscreen.hurry.core.GuardState
import java.io.File
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.SecretKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private val Context.securityDataStore by preferencesDataStore(name = "security_settings")

/** 注入单调时间与启动标识，让跨进程限速可独立验证。 */
internal class StoreClock(
    val elapsedMillis: () -> Long,
    val wallMillis: () -> Long,
    val bootCount: () -> Int,
)

/** 用 DataStore 保存设置和加盐校验值，HMAC 密钥仅保存在 AndroidKeyStore。 */
class SecurityStore internal constructor(
    private val dataStore: DataStore<Preferences>,
    private val keyAlias: String,
    private val clock: StoreClock,
) {
    constructor(context: Context) : this(
        context.applicationContext.securityDataStore,
        KEY_ALIAS,
        StoreClock(
            elapsedMillis = SystemClock::elapsedRealtime,
            wallMillis = System::currentTimeMillis,
            bootCount = {
                Settings.Global.getInt(context.applicationContext.contentResolver, Settings.Global.BOOT_COUNT, -1)
            },
        ),
    )

    val settings: Flow<AppSettings> = dataStore.data.map { preferences ->
        val credential = readCredential(preferences)
        readAttempts(preferences)
        val active = preferences[GUARD_ACTIVE] ?: false
        val snapshot = readSnapshot(preferences)
        if (active != (snapshot != null && snapshot.phase != GuardPhase.DISARMED)) {
            throw SecurityStorageException("守护记录不完整，无法确认上次守护状态")
        }
        if (active && credential == null) {
            throw SecurityStorageException("守护记录缺少 PIN 凭据")
        }
        val confirmationSeconds = preferences[CONFIRMATION_SECONDS] ?: GuardEngine.DEFAULT_CONFIRMATION_SECONDS
        if (confirmationSeconds !in GuardEngine.MIN_CONFIRMATION_SECONDS..GuardEngine.MAX_CONFIRMATION_SECONDS) {
            throw SecurityStorageException("确认时长超出允许范围")
        }
        val pinLength = readPinLength(preferences)
        val maxAttempts = preferences[MAX_ATTEMPTS] ?: GuardEngine.DEFAULT_MAX_ATTEMPTS
        val backgroundSeconds = preferences[BACKGROUND_SECONDS] ?: GuardEngine.DEFAULT_BACKGROUND_SECONDS
        if (maxAttempts !in GuardEngine.MIN_MAX_ATTEMPTS..GuardEngine.MAX_MAX_ATTEMPTS ||
            backgroundSeconds !in GuardEngine.MIN_BACKGROUND_SECONDS..GuardEngine.MAX_BACKGROUND_SECONDS
        ) {
            throw SecurityStorageException("报警规则超出允许范围")
        }
        val soundPath = preferences[ALARM_SOUND_PATH]
        val soundName = preferences[ALARM_SOUND_NAME]
        if ((soundPath == null) != (soundName == null) ||
            (soundPath != null && (!File(soundPath).isAbsolute || soundName.isNullOrBlank()))
        ) {
            throw SecurityStorageException("报警音频设置不完整或格式异常")
        }
        AppSettings(
            themeDark = preferences[THEME_DARK], pinSet = credential != null,
            wasGuarding = active, guardSnapshot = snapshot,
            confirmationSeconds = confirmationSeconds, alarmSoundPath = soundPath, alarmSoundName = soundName,
            pinLength = pinLength, maxAttempts = maxAttempts, backgroundSeconds = backgroundSeconds,
        )
    }.catch { error ->
        if (error is CancellationException) throw error
        if (error is SecurityStorageException) throw error
        throw SecurityStorageException("无法读取本机安全设置，请勿将当前状态视为已受保护", error)
    }

    /** 保存用户明确选择的深浅主题，不影响 PIN 和守护状态。 */
    suspend fun setTheme(dark: Boolean) = storageOperation {
        dataStore.edit { it[THEME_DARK] = dark }
        Unit
    }

    /** 保存下次开启守护使用的整数秒数，不修改已保存的挑战期限。 */
    suspend fun setConfirmationSeconds(seconds: Int) {
        require(seconds in GuardEngine.MIN_CONFIRMATION_SECONDS..GuardEngine.MAX_CONFIRMATION_SECONDS) {
            "确认时长必须为 3 至 30 秒"
        }
        storageOperation {
            dataStore.edit { it[CONFIRMATION_SECONDS] = seconds }
        }
    }

    /** 尚未设置 PIN 时可选择位数；已有凭据必须经 changePin 原子改码。 */
    suspend fun setPinLength(length: Int) {
        require(length == 4 || length == 6) { "PIN 仅支持 4 位或 6 位" }
        storageOperation {
            credentialMutex.withLock {
                dataStore.edit { preferences ->
                    if (readCredential(preferences) != null) {
                        throw SecurityStorageException("修改 PIN 位数需要验证旧 PIN 并设置新 PIN")
                    }
                    preferences[PIN_LENGTH] = length
                }
            }
        }
    }

    /** 保存下次守护使用的完整错误 PIN 次数上限，不修改进行中的挑战。 */
    suspend fun setMaxAttempts(attempts: Int) {
        require(attempts in GuardEngine.MIN_MAX_ATTEMPTS..GuardEngine.MAX_MAX_ATTEMPTS) { "输错次数必须为 1 至 5 次" }
        storageOperation { dataStore.edit { it[MAX_ATTEMPTS] = attempts } }
    }

    /** 保存下次守护中离开验证页面后允许的最长秒数。 */
    suspend fun setBackgroundSeconds(seconds: Int) {
        require(seconds in GuardEngine.MIN_BACKGROUND_SECONDS..GuardEngine.MAX_BACKGROUND_SECONDS) { "后台时长必须为 3 至 30 秒" }
        storageOperation { dataStore.edit { it[BACKGROUND_SECONDS] = seconds } }
    }

    /** 原子保存已导入私有目录的音频路径和显示名；文件导入与清理由调用方负责。 */
    suspend fun setAlarmSound(path: String, name: String) {
        require(File(path).isAbsolute) { "报警音频必须使用本机绝对文件路径" }
        require(name.isNotBlank()) { "报警音频显示名不能为空" }
        storageOperation {
            dataStore.edit {
                it[ALARM_SOUND_PATH] = path
                it[ALARM_SOUND_NAME] = name
            }
        }
    }

    /** 恢复内置报警音，只移除设置，不删除调用方管理的音频文件。 */
    suspend fun resetAlarmSound() = storageOperation {
        dataStore.edit {
            it.remove(ALARM_SOUND_PATH)
            it.remove(ALARM_SOUND_NAME)
        }
        Unit
    }

    /** 仅允许首次设置 PIN，已有凭据必须通过旧 PIN 验证后更新。 */
    suspend fun createPin(pin: String) {
        require(PinPolicy.isValidPin(pin)) { "PIN 必须是 4 位或 6 位数字" }
        storageOperation {
            credentialMutex.withLock {
                val previous = dataStore.data.first()
                if (readCredential(previous) != null) {
                    throw SecurityStorageException("PIN 已设置，请通过修改 PIN 完成更新")
                }
                if (pin.length != readPinLength(previous)) {
                    throw SecurityStorageException("PIN 位数与已选择的设置不一致")
                }
                val credential = createCredential(pin, loadOrCreateKey())
                dataStore.edit { preferences ->
                    writeCredential(preferences, credential)
                    preferences[PIN_LENGTH] = pin.length
                    clearAttempts(preferences)
                }
            }
        }
    }

    /** 校验旧 PIN 后一次性替换盐与校验值，提交成功前旧凭据始终有效。 */
    suspend fun changePin(oldPin: String, newPin: String): Boolean {
        require(PinPolicy.isValidPin(newPin)) { "PIN 必须是 4 位或 6 位数字" }
        return storageOperation {
            credentialMutex.withLock {
                if (!verifyPinLocked(oldPin)) return@withLock false
                val credential = createCredential(newPin, loadExistingKey())
                dataStore.edit { preferences ->
                    writeCredential(preferences, credential)
                    preferences[PIN_LENGTH] = newPin.length
                    clearAttempts(preferences)
                }
                true
            }
        }
    }

    /** 使用恒定时间比较校验 PIN，失败次数和等待期限跨进程持久化。 */
    suspend fun verifyPin(pin: String): Boolean = storageOperation {
        credentialMutex.withLock { verifyPinLocked(pin) }
    }

    /** 兼容简单开关调用，同时写入一致的守护阶段。 */
    suspend fun markGuarding(guarding: Boolean) {
        saveGuardState(GuardState(if (guarding) GuardPhase.WAITING_FOR_LOCK else GuardPhase.DISARMED))
    }

    /** 持久化服务状态；恢复时调用方须核对启动次数和当前系统锁定状态。 */
    suspend fun saveGuardState(state: GuardState) = storageOperation {
        val bootCount = clock.bootCount()
        dataStore.edit { preferences ->
            if (state.phase != GuardPhase.DISARMED && readCredential(preferences) == null) {
                throw SecurityStorageException("尚未设置 PIN，不能开启守护")
            }
            preferences[GUARD_ACTIVE] = state.phase != GuardPhase.DISARMED
            preferences[GUARD_PHASE] = state.phase.name
            preferences[GUARD_BOOT_COUNT] = bootCount
            preferences[GUARD_TOTAL_DURATION] = state.totalDurationMillis
            preferences[GUARD_SNAPSHOT_VERSION] = SNAPSHOT_VERSION
            preferences[GUARD_PIN_LENGTH] = state.pinLength
            preferences[GUARD_MAX_ATTEMPTS] = state.maxAttempts
            preferences[GUARD_BACKGROUND_SECONDS] = state.backgroundSeconds
            preferences[GUARD_INPUT_STARTED] = state.inputStarted
            preferences[GUARD_FAILED_ATTEMPTS] = state.failedAttempts
            preferences[GUARD_CONFIRMATION_DURATION] = state.confirmationDurationMillis
            state.deadlineElapsedRealtimeMillis?.let { preferences[GUARD_DEADLINE] = it }
                ?: preferences.remove(GUARD_DEADLINE)
            state.backgroundDeadlineElapsedRealtimeMillis?.let { preferences[GUARD_BACKGROUND_DEADLINE] = it }
                ?: preferences.remove(GUARD_BACKGROUND_DEADLINE)
        }
        Unit
    }

    /** 在共享互斥锁内完成校验和失败记录提交，避免并发请求绕过限速。 */
    private suspend fun verifyPinLocked(pin: String): Boolean {
        val preferences = dataStore.data.first()
        val credential = readCredential(preferences)
            ?: throw SecurityStorageException("尚未设置 PIN")
        val nowElapsed = clock.elapsedMillis()
        val nowWall = clock.wallMillis()
        val currentBoot = clock.bootCount()
        val attempts = readAttempts(preferences)
        val elapsedReset = attempts.retryDeadlineElapsedMillis - nowElapsed > PinPolicy.MAX_DELAY_MILLIS
        val normalized = if (attempts.retryDeadlineElapsedMillis > 0 && (attempts.bootCount != currentBoot || elapsedReset)) {
            val remaining = (attempts.retryDeadlineWallMillis - nowWall).coerceIn(0L, PinPolicy.MAX_DELAY_MILLIS)
            attempts.copy(retryDeadlineElapsedMillis = nowElapsed + remaining, bootCount = currentBoot)
        } else {
            attempts
        }
        if (normalized != attempts) dataStore.edit { writeAttempts(it, normalized) }
        val remaining = normalized.retryDeadlineElapsedMillis - nowElapsed
        if (remaining > 0) throw PinThrottledException(remaining)

        val valid = if (PinPolicy.isValidPin(pin) && pin.length == readPinLength(preferences)) {
            val candidate = verifier(pin, credential.salt, loadExistingKey())
            try {
                MessageDigest.isEqual(credential.verifier, candidate)
            } finally {
                candidate.fill(0)
            }
        } else {
            false
        }
        dataStore.edit { mutable ->
            if (valid) {
                clearAttempts(mutable)
            } else {
                val failureCount = (normalized.failureCount + 1).coerceAtMost(MAX_FAILURE_COUNT)
                val delay = PinPolicy.delayAfterFailure(failureCount)
                writeAttempts(
                    mutable,
                    Attempts(failureCount, nowElapsed + delay, nowWall + delay, currentBoot),
                )
            }
        }
        return valid
    }

    /** 区分从未设置与凭据损坏，部分缺失时禁止降级成首次设置。 */
    private fun readCredential(preferences: Preferences): Credential? {
        val saltValue = preferences[PIN_SALT]
        val verifierValue = preferences[PIN_VERIFIER]
        val version = preferences[PIN_VERSION]
        if (saltValue == null && verifierValue == null && version == null) return null
        if (saltValue == null || verifierValue == null || version != CREDENTIAL_VERSION) {
            throw SecurityStorageException("PIN 凭据不完整或版本不受支持，请勿覆盖已有数据")
        }
        return Credential(decodeSecret(saltValue), decodeSecret(verifierValue))
    }

    /** 旧版本只支持 4 位；未保存长度时沿用旧凭据语义，不重建校验值。 */
    private fun readPinLength(preferences: Preferences): Int {
        val length = preferences[PIN_LENGTH] ?: GuardEngine.DEFAULT_PIN_LENGTH
        if (length != 4 && length != 6) throw SecurityStorageException("PIN 位数设置异常")
        return length
    }

    /** 仅接受固定长度的规范 Base64，防止损坏字段被宽松解码吞掉。 */
    private fun decodeSecret(value: String): ByteArray {
        val decoded = try {
            Base64.decode(value, Base64.NO_WRAP)
        } catch (error: IllegalArgumentException) {
            throw SecurityStorageException("PIN 凭据格式损坏", error)
        }
        if (decoded.size != SECRET_SIZE || Base64.encodeToString(decoded, Base64.NO_WRAP) != value) {
            throw SecurityStorageException("PIN 凭据长度或编码异常")
        }
        return decoded
    }

    /** 每次设置或改码使用新随机盐，磁盘上只保留不可逆校验值。 */
    private fun createCredential(pin: String, key: SecretKey): Credential {
        val salt = ByteArray(SECRET_SIZE).also { SecureRandom().nextBytes(it) }
        return Credential(salt, verifier(pin, salt, key))
    }

    /** 绑定用途、版本和随机盐计算 HMAC，计算后清除临时 PIN 字节。 */
    private fun verifier(pin: String, salt: ByteArray, key: SecretKey): ByteArray {
        val pinBytes = pin.toByteArray(Charsets.US_ASCII)
        return try {
            Mac.getInstance(KeyProperties.KEY_ALGORITHM_HMAC_SHA256).apply {
                init(key)
                update("lockScreenHurry:pin:v1:".toByteArray(Charsets.US_ASCII))
                update(salt)
            }.doFinal(pinBytes)
        } finally {
            pinBytes.fill(0)
        }
    }

    /** 验证已有 PIN 时只读取原密钥，密钥丢失不能自动生成替代品。 */
    private fun loadExistingKey(): SecretKey {
        val keyStore = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        return (keyStore.getEntry(keyAlias, null) as? KeyStore.SecretKeyEntry)?.secretKey
            ?: throw SecurityStorageException("本机 PIN 密钥已丢失，无法验证已有凭据")
    }

    /** 仅首次设置路径可以创建密钥，独立 PIN 不绑定系统指纹认证。 */
    private fun loadOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        if (keyStore.containsAlias(keyAlias)) return loadExistingKey()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_HMAC_SHA256, KEYSTORE_PROVIDER).apply {
            init(
                KeyGenParameterSpec.Builder(keyAlias, KeyProperties.PURPOSE_SIGN)
                    .setKeySize(256)
                    .setDigests(KeyProperties.DIGEST_SHA256)
                    .setUserAuthenticationRequired(false)
                    .build(),
            )
        }.generateKey()
    }

    /** 校验快照阶段和期限，未知或不完整状态必须显式报告。 */
    private fun readSnapshot(preferences: Preferences): GuardSnapshot? {
        val phaseValue = preferences[GUARD_PHASE]
        val deadline = preferences[GUARD_DEADLINE]
        val bootCount = preferences[GUARD_BOOT_COUNT]
        val savedDuration = preferences[GUARD_TOTAL_DURATION]
        val version = preferences[GUARD_SNAPSHOT_VERSION]
        val ruleFields = listOf(
            preferences[GUARD_PIN_LENGTH], preferences[GUARD_MAX_ATTEMPTS],
            preferences[GUARD_BACKGROUND_SECONDS], preferences[GUARD_INPUT_STARTED],
            preferences[GUARD_FAILED_ATTEMPTS], preferences[GUARD_CONFIRMATION_DURATION],
        )
        val backgroundDeadline = preferences[GUARD_BACKGROUND_DEADLINE]
        if (phaseValue == null && deadline == null && bootCount == null && savedDuration == null &&
            version == null && ruleFields.all { it == null } && backgroundDeadline == null
        ) return null
        if (phaseValue == null || bootCount == null) throw SecurityStorageException("守护快照不完整")
        if (version == null) {
            if (ruleFields.any { it != null } || backgroundDeadline != null) throw SecurityStorageException("守护规则快照不完整")
        } else if (version != SNAPSHOT_VERSION || ruleFields.any { it == null } || savedDuration == null) {
            throw SecurityStorageException("守护规则快照不完整或版本不受支持")
        }
        val phase = try {
            GuardPhase.valueOf(phaseValue)
        } catch (error: IllegalArgumentException) {
            throw SecurityStorageException("无法识别已保存的守护阶段", error)
        }
        val snapshot = GuardSnapshot(
            phase, deadline, bootCount, savedDuration ?: GuardEngine.CHALLENGE_DURATION_MILLIS,
            pinLength = preferences[GUARD_PIN_LENGTH] ?: GuardEngine.DEFAULT_PIN_LENGTH,
            maxAttempts = preferences[GUARD_MAX_ATTEMPTS] ?: GuardEngine.DEFAULT_MAX_ATTEMPTS,
            backgroundSeconds = preferences[GUARD_BACKGROUND_SECONDS] ?: GuardEngine.DEFAULT_BACKGROUND_SECONDS,
            inputStarted = preferences[GUARD_INPUT_STARTED] ?: false,
            failedAttempts = preferences[GUARD_FAILED_ATTEMPTS] ?: 0,
            backgroundDeadlineElapsedRealtimeMillis = backgroundDeadline,
            confirmationDurationMillis = preferences[GUARD_CONFIRMATION_DURATION] ?: savedDuration ?: GuardEngine.CHALLENGE_DURATION_MILLIS,
        )
        try {
            snapshot.toGuardState()
        } catch (error: IllegalArgumentException) {
            throw SecurityStorageException("守护截止时间异常", error)
        }
        return snapshot
    }

    /** 读取完整的失败记录，避免损坏存储被当作无限次免费尝试。 */
    private fun readAttempts(preferences: Preferences): Attempts {
        val presentFields = listOf(
            preferences[PIN_FAILURES], preferences[PIN_RETRY_ELAPSED],
            preferences[PIN_RETRY_WALL], preferences[PIN_RETRY_BOOT],
        ).count { it != null }
        if (presentFields != 0 && presentFields != 4) throw SecurityStorageException("PIN 重试记录不完整")
        val result = Attempts(
            preferences[PIN_FAILURES] ?: 0,
            preferences[PIN_RETRY_ELAPSED] ?: 0L,
            preferences[PIN_RETRY_WALL] ?: 0L,
            preferences[PIN_RETRY_BOOT] ?: -1,
        )
        if (result.failureCount !in 0..MAX_FAILURE_COUNT || result.retryDeadlineElapsedMillis < 0 || result.retryDeadlineWallMillis < 0) {
            throw SecurityStorageException("PIN 重试记录异常")
        }
        return result
    }

    private fun writeCredential(preferences: MutablePreferences, credential: Credential) {
        preferences[PIN_VERSION] = CREDENTIAL_VERSION
        preferences[PIN_SALT] = Base64.encodeToString(credential.salt, Base64.NO_WRAP)
        preferences[PIN_VERIFIER] = Base64.encodeToString(credential.verifier, Base64.NO_WRAP)
    }

    private fun writeAttempts(preferences: MutablePreferences, attempts: Attempts) {
        preferences[PIN_FAILURES] = attempts.failureCount
        preferences[PIN_RETRY_ELAPSED] = attempts.retryDeadlineElapsedMillis
        preferences[PIN_RETRY_WALL] = attempts.retryDeadlineWallMillis
        preferences[PIN_RETRY_BOOT] = attempts.bootCount
    }

    private fun clearAttempts(preferences: MutablePreferences) {
        preferences.remove(PIN_FAILURES)
        preferences.remove(PIN_RETRY_ELAPSED)
        preferences.remove(PIN_RETRY_WALL)
        preferences.remove(PIN_RETRY_BOOT)
    }

    /** 磁盘和密钥操作移到 IO，保留取消语义并向上报告可识别的存储错误。 */
    private suspend fun <T> storageOperation(block: suspend () -> T): T = withContext(Dispatchers.IO) {
        try {
            block()
        } catch (error: CancellationException) {
            throw error
        } catch (error: PinThrottledException) {
            throw error
        } catch (error: SecurityStorageException) {
            throw error
        } catch (error: Exception) {
            throw SecurityStorageException("安全存储操作失败，已有凭据未被主动清除", error)
        }
    }

    private data class Credential(val salt: ByteArray, val verifier: ByteArray)
    private data class Attempts(
        val failureCount: Int,
        val retryDeadlineElapsedMillis: Long,
        val retryDeadlineWallMillis: Long,
        val bootCount: Int,
    )

    companion object {
        private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
        private const val KEY_ALIAS = "cn.lockscreen.hurry.pin.hmac.v1"
        private const val CREDENTIAL_VERSION = 1
        private const val SECRET_SIZE = 32
        private const val MAX_FAILURE_COUNT = 100
        private const val SNAPSHOT_VERSION = 2
        private val credentialMutex = Mutex()
        private val THEME_DARK = booleanPreferencesKey("theme_dark")
        private val CONFIRMATION_SECONDS = intPreferencesKey("confirmation_seconds")
        private val PIN_LENGTH = intPreferencesKey("pin_length")
        private val MAX_ATTEMPTS = intPreferencesKey("max_attempts")
        private val BACKGROUND_SECONDS = intPreferencesKey("background_seconds")
        private val ALARM_SOUND_PATH = stringPreferencesKey("alarm_sound_path")
        private val ALARM_SOUND_NAME = stringPreferencesKey("alarm_sound_name")
        private val PIN_VERSION = intPreferencesKey("pin_version")
        private val PIN_SALT = stringPreferencesKey("pin_salt")
        private val PIN_VERIFIER = stringPreferencesKey("pin_verifier")
        private val PIN_FAILURES = intPreferencesKey("pin_failures")
        private val PIN_RETRY_ELAPSED = longPreferencesKey("pin_retry_elapsed")
        private val PIN_RETRY_WALL = longPreferencesKey("pin_retry_wall")
        private val PIN_RETRY_BOOT = intPreferencesKey("pin_retry_boot")
        private val GUARD_ACTIVE = booleanPreferencesKey("guard_active")
        private val GUARD_PHASE = stringPreferencesKey("guard_phase")
        private val GUARD_DEADLINE = longPreferencesKey("guard_deadline_elapsed")
        private val GUARD_BOOT_COUNT = intPreferencesKey("guard_boot_count")
        private val GUARD_TOTAL_DURATION = longPreferencesKey("guard_total_duration_millis")
        private val GUARD_SNAPSHOT_VERSION = intPreferencesKey("guard_snapshot_version")
        private val GUARD_PIN_LENGTH = intPreferencesKey("guard_pin_length")
        private val GUARD_MAX_ATTEMPTS = intPreferencesKey("guard_max_attempts")
        private val GUARD_BACKGROUND_SECONDS = intPreferencesKey("guard_background_seconds")
        private val GUARD_INPUT_STARTED = booleanPreferencesKey("guard_input_started")
        private val GUARD_FAILED_ATTEMPTS = intPreferencesKey("guard_failed_attempts")
        private val GUARD_CONFIRMATION_DURATION = longPreferencesKey("guard_confirmation_duration_millis")
        private val GUARD_BACKGROUND_DEADLINE = longPreferencesKey("guard_background_deadline_elapsed")
    }
}
