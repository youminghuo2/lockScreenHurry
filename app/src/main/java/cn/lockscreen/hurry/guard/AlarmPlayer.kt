package cn.lockscreen.hurry.guard

import android.app.NotificationManager
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.VibrationAttributes
import android.os.VibratorManager
import cn.lockscreen.hurry.R
import cn.lockscreen.hurry.data.AlarmSoundImporter
import java.io.File
import java.io.FileInputStream

/** 使用闹钟通道播放私有铃声并保留内置回退；所有调用由主线程串行执行。 */
class AlarmPlayer(private val context: Context) {
    private val manager = context.getSystemService(AudioManager::class.java)
    private val vibrator = context.getSystemService(VibratorManager::class.java).defaultVibrator
    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ALARM)
        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        .setAudioAttributes(attributes).setOnAudioFocusChangeListener { }.build()
    private var player: MediaPlayer? = null
    private var active = false
    private var generation = 0L

    fun start(): Boolean = startAlarm()

    /** 读取系统对闹钟通道的限制，用于开启前检查、试听和报警提示。 */
    fun soundRestriction(): String? {
        val notifications = context.getSystemService(NotificationManager::class.java)
        val filter = notifications.currentInterruptionFilter
        if (filter == NotificationManager.INTERRUPTION_FILTER_NONE) return "勿扰模式已屏蔽闹钟，请在系统勿扰设置中允许闹钟。"
        if (filter == NotificationManager.INTERRUPTION_FILTER_PRIORITY) {
            val categories = try { notifications.consolidatedNotificationPolicy.priorityCategories }
            catch (_: SecurityException) { null }
            if (categories != null && (categories and NotificationManager.Policy.PRIORITY_CATEGORY_ALARMS) == 0) {
                return "当前勿扰规则屏蔽了闹钟，请在系统勿扰设置中允许闹钟。"
            }
        }
        return if (manager.isStreamMute(AudioManager.STREAM_ALARM) || manager.getStreamVolume(AudioManager.STREAM_ALARM) == 0) {
            "闹钟通道已静音，请在系统声音设置中调高闹钟音量。"
        } else null
    }

    /** 优先播放已经导入的私有文件；启动失败时立即回退，声音与振动分别尝试。 */
    fun startAlarm(path: String? = null): Boolean {
        if (player != null) return true
        active = true
        val session = ++generation
        try { manager.requestAudioFocus(focus) }
        catch (_: RuntimeException) { /* 后台焦点被系统拒绝时，仍分别尝试声音和振动。 */ }
        val custom = AlarmSoundImporter.resolveFile(context, path)
        val audioStarted = (custom != null && playSource(custom, session)) || playSource(null, session)
        // 声音与振动独立尝试，某一路被系统拒绝时保留另一路提醒。
        try {
            vibrator.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 450, 250, 450, 750), 0),
                VibrationAttributes.Builder().setUsage(VibrationAttributes.USAGE_ALARM).build())
        } catch (_: RuntimeException) { /* 不因缺少振动硬件或系统限制而中断已启动的声音。 */ }
        return audioStarted
    }

    /** 只允许本次播放实例触发回退，避免旧错误回调在停止后重新响起。 */
    private fun playSource(file: File?, session: Long): Boolean {
        if (!active || session != generation) return false
        val created = try { MediaPlayer() }
        catch (_: RuntimeException) { return false }
        player = created
        return try {
            created.setOnErrorListener { failed, _, _ ->
                if (active && session == generation && player === failed) {
                    releasePlayer(failed)
                    if (file != null) playSource(null, session)
                }
                true
            }
            created.setAudioAttributes(attributes)
            if (file != null) {
                FileInputStream(file).use { created.setDataSource(it.fd) }
            } else {
                context.resources.openRawResourceFd(R.raw.night_alarm).use {
                    created.setDataSource(it.fileDescriptor, it.startOffset, it.length)
                }
            }
            created.setWakeMode(context, PowerManager.PARTIAL_WAKE_LOCK)
            created.isLooping = true
            created.setVolume(0.95f, 0.95f)
            created.prepare()
            created.start()
            true
        } catch (_: Exception) {
            releasePlayer(created)
            false
        }
    }

    private fun releasePlayer(expected: MediaPlayer? = player) {
        if (expected == null) return
        if (player === expected) player = null
        try { expected.setOnErrorListener(null) }
        catch (_: RuntimeException) { /* 错误状态的播放器仍须释放。 */ }
        try { expected.release() }
        catch (_: RuntimeException) { /* 释放失败不能阻断振动和焦点的清理。 */ }
    }

    /** 试听离开页面、确认报警或服务销毁时，统一结束所有提醒资源。 */
    fun stop() {
        if (!active) return
        active = false
        generation++
        releasePlayer()
        try { vibrator.cancel() } catch (_: RuntimeException) { /* 系统已结束振动时仍释放音频。 */ }
        try { manager.abandonAudioFocusRequest(focus) } catch (_: RuntimeException) { /* 后台音频策略可能拒绝焦点操作。 */ }
    }
}
