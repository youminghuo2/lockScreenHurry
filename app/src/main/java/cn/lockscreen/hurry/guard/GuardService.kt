package cn.lockscreen.hurry.guard

import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import cn.lockscreen.hurry.HurryApplication
import cn.lockscreen.hurry.MainActivity
import cn.lockscreen.hurry.R
import cn.lockscreen.hurry.core.GuardEngine
import cn.lockscreen.hurry.core.GuardPhase
import cn.lockscreen.hurry.core.GuardState
import cn.lockscreen.hurry.data.PinThrottledException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** 睡前手动启动的解锁监听服务：真实状态和绝对截止时间不由 Activity 持有。 */
class GuardService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val store get() = (application as HurryApplication).securityStore
    private val keyguard by lazy { getSystemService(KeyguardManager::class.java) }
    private val notifications by lazy { getSystemService(NotificationManager::class.java) }
    private lateinit var alarm: AlarmPlayer
    private lateinit var overlay: ChallengeOverlay
    private var engine = GuardEngine()
    private var alarmSoundPath: String? = null
    private var ticker: Job? = null
    private var initialized = false
    private var starting = false
    private var wakeLock: PowerManager.WakeLock? = null
    private var lockProbe: Job? = null
    private var lockProbeWake: PowerManager.WakeLock? = null
    private val persistence = Mutex()
    private var stopping = false
    private var leftWhileCheckingAt: Long? = null

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (!initialized || stopping) return
            when (intent.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    onVerificationLeft()
                    observeRealLock()
                }
                Intent.ACTION_SCREEN_ON -> if (keyguard.isDeviceLocked) update(engine.deviceLocked())
                Intent.ACTION_USER_PRESENT -> if (!keyguard.isKeyguardLocked) {
                    update(engine.deviceUnlocked(SystemClock.elapsedRealtime()))
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        GuardRuntime.service = this
        alarm = AlarmPlayer(this)
        overlay = ChallengeOverlay(this, store, ::onVerificationLeft)
        notifications.createNotificationChannel(NotificationChannel(CHANNEL, "夜间守护", NotificationManager.IMPORTANCE_LOW).apply {
            description = "显示守护状态；停止守护需要在应用内验证 PIN"
            setSound(null, null)
            enableVibration(false)
        })
        // 这些 action 均为系统受保护广播；USER_PRESENT 可能由非 system UID 的 SystemUI 发出。
        // 必须接收其广播，但绝不在这个 exported receiver 中添加自定义 action。
        registerReceiver(receiver, IntentFilter().apply {
            addAction(Intent.ACTION_USER_PRESENT)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
        }, RECEIVER_EXPORTED)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        foreground(engine.state.phase == GuardPhase.ALARM)
        if (!starting && !initialized) {
            starting = true
            scope.launch {
                try {
                    val saved = store.settings.first()
                    if (!saved.pinSet) { stopSelf(); return@launch }
                    // 系统重建时无法证明遗漏期间没有解锁，保守提醒，绝不悄悄重置六秒。
                    // 本晚的时长和声音在开启时固定；设置不会修改正在进行的挑战。
                    val recovered = saved.guardSnapshot.takeIf { saved.wasGuarding }
                    val durationMillis = recovered?.confirmationDurationMillis ?: (saved.confirmationSeconds * 1000L)
                    alarmSoundPath = saved.alarmSoundPath
                    engine = GuardEngine(GuardState(
                        phase = if (saved.wasGuarding) GuardPhase.ALARM else GuardPhase.DISARMED,
                        totalDurationMillis = durationMillis,
                        pinLength = recovered?.pinLength ?: saved.pinLength,
                        maxAttempts = recovered?.maxAttempts ?: saved.maxAttempts,
                        backgroundSeconds = recovered?.backgroundSeconds ?: saved.backgroundSeconds,
                        failedAttempts = recovered?.failedAttempts ?: 0,
                    ))
                    initialized = true
                    update(if (saved.wasGuarding) engine.state else engine.arm())
                    if (saved.wasGuarding) GuardRuntime.mutable.value = GuardRuntime.mutable.value.copy(message = "守护曾中断，已恢复提醒；请输入 PIN 确认。")
                    if (keyguard.isDeviceLocked) update(engine.deviceLocked())
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) {
                    GuardRuntime.mutable.value = RuntimeState(message = "无法读取安全设置，请重新打开应用检查。")
                    stopSelf()
                }
            }
        }
        return START_STICKY
    }

    /** 首位输入只由引擎补足一次；先检查绝对期限，过时输入不能推迟报警。 */
    fun onInputStarted() {
        if (!initialized || stopping) return
        val previous = engine.state
        val next = engine.firstInput(SystemClock.elapsedRealtime())
        if (next != previous) update(next)
    }

    /** Activity 退出时，独立确认层仍在前台即可继续原期限，避免双重生命周期误判。 */
    fun onActivityVerificationLeft() {
        if (!overlay.isShowing) onVerificationLeft()
    }

    /** 确认层失焦或屏幕关闭收紧一次截止时间，返回前台不撤销该限制。 */
    internal fun onVerificationLeft() {
        if (!initialized || stopping) return
        val previous = engine.state
        val now = SystemClock.elapsedRealtime()
        if (previous.phase != GuardPhase.CHALLENGE && previous.phase != GuardPhase.ALARM) {
            // 关闭守护的校验可能晚于 Home 事件返回，失败时从真正离开的时刻收紧期限。
            if (GuardRuntime.state.value.checking && leftWhileCheckingAt == null) leftWhileCheckingAt = now
            return
        }
        val runtime = GuardRuntime.mutable.value
        GuardRuntime.mutable.value = runtime.copy(inputResetVersion = runtime.inputResetVersion + 1)
        val next = engine.leftVerification(now)
        if (next != previous) update(next)
    }

    /** PIN 在服务端验证，通知或外部 Intent 都没有免验证的关闭路径。 */
    fun confirmPin(pin: String, stopGuard: Boolean) {
        if (!initialized || GuardRuntime.mutable.value.checking || stopping) return
        if (pin.length != engine.state.pinLength || pin.any { it !in '0'..'9' }) return
        val submittedAt = SystemClock.elapsedRealtime()
        val previous = engine.state
        val submitted = engine.pinSubmitted(submittedAt)
        if (submitted != previous) update(submitted)
        GuardRuntime.mutable.value = GuardRuntime.mutable.value.copy(checking = true, pinError = null)
        scope.launch {
            try {
                val valid = store.verifyPin(pin)
                if (valid) {
                    if (stopGuard) {
                        // 先落盘，失败时保留服务与报警。
                        stopping = true
                        persistence.withLock { store.saveGuardState(GuardState()) }
                        update(engine.disarm(), persist = false)
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    } else {
                        update(engine.confirm())
                        // 在重新锁定的设备上确认后，应继续等待下一次真实解锁。
                        if (keyguard.isDeviceLocked) update(engine.deviceLocked())
                    }
                } else {
                    engine.rejectPin(submittedAt)
                    leftWhileCheckingAt?.let(engine::leftVerification)
                    val failed = engine.tick(SystemClock.elapsedRealtime())
                    update(failed)
                    GuardRuntime.mutable.value = GuardRuntime.mutable.value.copy(pinError =
                        if (failed.phase == GuardPhase.ALARM) "PIN 不正确，正在报警；输入正确 PIN 停止提醒"
                        else "PIN 不正确，还可尝试 ${(failed.maxAttempts - failed.failedAttempts).coerceAtLeast(0)} 次")
                }
            } catch (e: CancellationException) { throw e }
            catch (limit: PinThrottledException) {
                GuardRuntime.mutable.value = GuardRuntime.mutable.value.copy(pinError = limit.message)
            } catch (_: Exception) {
                stopping = false
                GuardRuntime.mutable.value = GuardRuntime.mutable.value.copy(pinError = "PIN 校验暂不可用，请保留应用数据并重试")
            } finally {
                leftWhileCheckingAt = null
                GuardRuntime.mutable.value = GuardRuntime.mutable.value.copy(checking = false)
            }
        }
    }

    /** 切换副作用只依赖业务状态，动画和重复广播不能延长挑战。 */
    private fun update(state: GuardState, persist: Boolean = true) {
        val previous = GuardRuntime.mutable.value.guard
        val remaining = state.deadlineElapsedRealtimeMillis?.let { (it - SystemClock.elapsedRealtime()).coerceAtLeast(0) } ?: state.totalDurationMillis
        val runtime = GuardRuntime.mutable.value
        GuardRuntime.mutable.value = runtime.copy(
            running = true, starting = false, guard = state, remainingMillis = remaining,
            pinError = null, alarmSoundIssue = null, message = runtime.message.takeIf { previous.phase == state.phase },
        )
        if (persist && !stopping) scope.launch {
            try { persistence.withLock { if (!stopping) store.saveGuardState(state) } }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { GuardRuntime.mutable.value = GuardRuntime.mutable.value.copy(message = "守护状态保存失败，请停止后重新开启。") }
        }
        if (state.phase == GuardPhase.CHALLENGE || state.phase == GuardPhase.ALARM) {
            if (!overlay.show()) GuardRuntime.mutable.value = GuardRuntime.mutable.value.copy(message = "确认层未能显示，请点击通知输入 PIN；到时仍会报警。")
            if (state.phase == GuardPhase.CHALLENGE && previous.phase != GuardPhase.CHALLENGE) {
                // 首位输入可能接近原期限，覆盖初始时长与一次补时的最大总和。
                wakeLock = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "$packageName:challenge").apply {
                    acquire(state.confirmationDurationMillis + (if (state.pinLength == 6) 15_000L else 10_000L) + 4_000L)
                }
            }
            if (state.phase == GuardPhase.CHALLENGE &&
                (state.deadlineElapsedRealtimeMillis != previous.deadlineElapsedRealtimeMillis || ticker?.isActive != true)) {
                scheduleCountdown(requireNotNull(state.deadlineElapsedRealtimeMillis))
            }
            if (state.phase == GuardPhase.ALARM) {
                ticker?.cancel(); ticker = null
                try { foreground(true) }
                catch (_: RuntimeException) { GuardRuntime.mutable.value = GuardRuntime.mutable.value.copy(message = "系统限制了后台声音，请打开应用确认。") }
                // 熄屏到期时先让播放器接管唤醒，再释放确认阶段的锁。
                val playing = try { alarm.startAlarm(alarmSoundPath) } finally { releaseWakeLock() }
                val issue = alarm.soundRestriction() ?: if (!playing) "警报声音未能播放，请确认后重新试听铃声。" else null
                GuardRuntime.mutable.value = GuardRuntime.mutable.value.copy(alarmSoundIssue = issue)
            }
        } else {
            ticker?.cancel(); ticker = null
            overlay.hide()
            alarm.stop()
            releaseWakeLock()
            foreground(false)
        }
        if (previous.phase != state.phase) notifications.notify(NOTIFICATION_ID, notification())
    }

    /** 按下一次可见秒数变化和绝对截止时间唤醒，期限收紧或补时后替换旧任务。 */
    private fun scheduleCountdown(deadline: Long) {
        ticker?.cancel()
        ticker = scope.launch {
            var remaining = deadline - SystemClock.elapsedRealtime()
            while (remaining > 0L) {
                GuardRuntime.mutable.value = GuardRuntime.mutable.value.copy(remainingMillis = remaining)
                delay((remaining - 1L) % 1_000L + 1L)
                remaining = deadline - SystemClock.elapsedRealtime()
            }
            update(engine.tick(SystemClock.elapsedRealtime()))
        }
    }

    /** 屏幕关闭不等于安全锁定；短时核对真实锁定状态，不进行整夜轮询。 */
    private fun observeRealLock() {
        if (engine.state.phase !in listOf(GuardPhase.WAITING_FOR_LOCK, GuardPhase.VERIFIED)) return
        lockProbe?.cancel()
        lockProbeWake?.let { if (it.isHeld) it.release() }
        val probeWake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "$packageName:lock-check").apply { acquire(6500) }
        lockProbeWake = probeWake
        lockProbe = scope.launch {
            try {
                repeat(24) {
                    if (stopping) return@launch
                    if (keyguard.isDeviceLocked) { update(engine.deviceLocked()); return@launch }
                    delay(250)
                }
            } finally {
                if (probeWake.isHeld) probeWake.release()
                if (lockProbeWake === probeWake) lockProbeWake = null
            }
        }
    }

    private fun foreground(playing: Boolean) {
        val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE or
            (if (playing) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0) else 0
        startForeground(NOTIFICATION_ID, notification(), type)
    }

    private fun notification(): Notification {
        val text = when (engine.state.phase) {
            GuardPhase.WAITING_FOR_LOCK -> "请按电源键锁屏，锁屏后开始守护"
            GuardPhase.ARMED -> "守护中 · 解锁后请在 ${engine.state.confirmationDurationMillis / 1000} 秒内开始输入 PIN"
            GuardPhase.CHALLENGE -> "请打开应用输入 PIN，倒计时仍在继续"
            GuardPhase.ALARM -> "正在提醒 · 输入 PIN 停止本次报警"
            GuardPhase.VERIFIED -> "本次已确认 · 再次锁屏后继续守护"
            else -> "正在准备守护"
        }
        val activity = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val open = PendingIntent.getActivity(this, 0, activity, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return NotificationCompat.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_guard)
            .setContentTitle("夜间守护").setContentText(text).setContentIntent(open)
            .setCategory(NotificationCompat.CATEGORY_SERVICE).setOngoing(true).setSilent(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE).build()
    }

    private fun releaseWakeLock() { wakeLock?.let { if (it.isHeld) it.release() }; wakeLock = null }
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onTaskRemoved(rootIntent: Intent?) {
        onVerificationLeft()
        super.onTaskRemoved(rootIntent)
    }
    override fun onDestroy() {
        stopping = true
        unregisterReceiver(receiver)
        overlay.hide()
        alarm.stop()
        releaseWakeLock()
        lockProbe?.cancel()
        lockProbeWake?.let { if (it.isHeld) it.release() }
        scope.cancel()
        GuardRuntime.service = null
        GuardRuntime.mutable.value = RuntimeState(message = GuardRuntime.state.value.message.takeIf { !initialized })
        super.onDestroy()
    }

    companion object {
        internal const val CHANNEL = "night_guard"
        private const val NOTIFICATION_ID = 61
        /** 同步关闭配置入口，避免服务读取设置前发生 PIN 长度变更。 */
        fun arm(context: Context) {
            if (GuardRuntime.state.value.running || GuardRuntime.state.value.starting) return
            GuardRuntime.mutable.value = GuardRuntime.mutable.value.copy(starting = true, message = null)
            try { context.startForegroundService(Intent(context, GuardService::class.java)) }
            catch (error: RuntimeException) {
                GuardRuntime.mutable.value = GuardRuntime.mutable.value.copy(starting = false)
                throw error
            }
        }
    }
}
