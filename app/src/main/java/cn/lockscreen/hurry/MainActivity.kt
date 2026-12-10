package cn.lockscreen.hurry

import android.Manifest
import android.app.NotificationManager
import android.app.KeyguardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Bundle
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import cn.lockscreen.hurry.core.GuardPhase
import cn.lockscreen.hurry.core.GuardState
import cn.lockscreen.hurry.data.PinThrottledException
import cn.lockscreen.hurry.data.SecurityStore
import cn.lockscreen.hurry.data.AlarmSoundImporter
import cn.lockscreen.hurry.data.AlarmSoundImportException
import cn.lockscreen.hurry.guard.AlarmPlayer
import cn.lockscreen.hurry.guard.GuardRuntime
import cn.lockscreen.hurry.guard.GuardService
import cn.lockscreen.hurry.ui.HomeScreen
import cn.lockscreen.hurry.ui.HomeUiState
import cn.lockscreen.hurry.ui.GuardChallengeScreen
import cn.lockscreen.hurry.ui.GuardSettingsSheet
import cn.lockscreen.hurry.ui.NightGuardTheme
import cn.lockscreen.hurry.ui.PinMode
import cn.lockscreen.hurry.ui.PinScreen
import cn.lockscreen.hurry.ui.SettingsTab
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

private enum class Page { HOME, SETUP, SETUP_CONFIRM, STOP, CHANGE_OLD, CHANGE_NEW, CHANGE_CONFIRM }

/** 主入口只处理可见页面和权限跳转；外部 Intent 无法触发守护或解除操作。 */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        volumeControlStream = AudioManager.STREAM_ALARM
        val store = (application as HurryApplication).securityStore
        setContent { NightGuardApp(store) }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        GuardRuntime.onUserLeaveHint()
    }

    /** 连接首页、PIN 页面和系统权限；敏感输入仅在本次组合的内存中存在。 */
    @Composable
    private fun NightGuardApp(store: SecurityStore) {
        val factory = remember(store) { object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = MainViewModel(store) as T
        } }
        val model: MainViewModel = viewModel(factory = factory)
        val settingsUi by model.state.collectAsStateWithLifecycle()
        val runtime by GuardRuntime.state.collectAsStateWithLifecycle()
        val settings = settingsUi.settings
        val dark = settings?.themeDark ?: isSystemInDarkTheme()
        var page by remember { mutableStateOf(Page.HOME) }
        var candidatePin by remember { mutableStateOf("") }
        var previousPin by remember { mutableStateOf("") }
        var pinError by remember { mutableStateOf<String?>(null) }
        var status by remember { mutableStateOf<String?>(null) }
        var busy by remember { mutableStateOf(false) }
        var permissionsVisible by rememberSaveable { mutableStateOf(false) }
        var readinessVersion by remember { mutableIntStateOf(0) }
        var previewing by remember { mutableStateOf(false) }
        var editJob by remember { mutableStateOf<Job?>(null) }
        var settingsTab by rememberSaveable { mutableStateOf<SettingsTab?>(null) }
        val settingsVisible = settingsTab != null
        var pendingAudio by rememberSaveable { mutableStateOf<String?>(null) }
        var openNotificationSettings by rememberSaveable { mutableStateOf(false) }
        var requestedPinLength by remember { mutableStateOf<Int?>(null) }
        var configurationBusy by remember { mutableStateOf(false) }
        var importJob by remember { mutableStateOf<Job?>(null) }
        var previewJob by remember { mutableStateOf<Job?>(null) }
        val scope = rememberCoroutineScope()
        val previewPlayer = remember { AlarmPlayer(this@MainActivity) }
        val soundImporter = remember { AlarmSoundImporter(this@MainActivity) }
        val challenge = runtime.running && runtime.guard.phase in listOf(GuardPhase.CHALLENGE, GuardPhase.ALARM)
        val currentChallenge by rememberUpdatedState(challenge)
        DisposableEffect(dark) {
            WindowCompat.getInsetsController(window, window.decorView).apply {
                isAppearanceLightStatusBars = !dark
                isAppearanceLightNavigationBars = !dark
            }
            onDispose { }
        }
        val preparation = remember(readinessVersion) { readPreparation(previewPlayer) }
        val requestNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            openNotificationSettings = !granted && !shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS)
            readinessVersion++
        }
        val homeState = settings?.let { saved ->
            val guard = runtime.guard
            HomeUiState(
                dark = dark, pinSet = saved.pinSet, phase = guard.phase, pendingSetup = preparation.pending,
                starting = runtime.starting, interrupted = saved.wasGuarding && !runtime.running && !runtime.starting,
                statusMessage = runtime.message ?: status,
                pinLength = if (runtime.running) guard.pinLength else saved.pinLength,
                confirmationSeconds = if (runtime.running) (guard.confirmationDurationMillis / 1_000L).toInt() else saved.confirmationSeconds,
                maxAttempts = if (runtime.running) guard.maxAttempts else saved.maxAttempts,
                backgroundSeconds = if (runtime.running) guard.backgroundSeconds else saved.backgroundSeconds,
                alarmSoundName = saved.alarmSoundName ?: "内置铃声", customSound = saved.alarmSoundPath != null,
                configurationBusy = configurationBusy || busy, previewing = previewing,
                motionEnabled = !settingsVisible && !permissionsVisible,
            )
        }

        fun resetPage() {
            page = Page.HOME; candidatePin = ""; previousPin = ""; pinError = null; requestedPinLength = null
        }
        fun stopPreview() { previewJob?.cancel(); previewJob = null; previewPlayer.stop(); previewing = false }
        fun showPin(next: Page) { stopPreview(); pinError = null; settingsTab = null; page = next }
        fun showSettings(tab: SettingsTab) {
            stopPreview()
            status = null
            settingsTab = tab
        }
        fun showPreparation() {
            stopPreview()
            settingsTab = null
            readinessVersion++
            permissionsVisible = true
        }
        fun canConfigure(): Boolean = !GuardRuntime.state.value.running && !GuardRuntime.state.value.starting && settings?.wasGuarding == false && !configurationBusy && !busy
        fun changeConfiguration(change: suspend () -> Unit) {
            if (!canConfigure()) return
            configurationBusy = true
            scope.launch {
                try { change() }
                catch (error: CancellationException) { throw error }
                catch (_: Exception) { status = "设置未能保存，请重试。" }
                finally { configurationBusy = false }
            }
        }
        fun previewSound() {
            if (!canConfigure()) return
            if (previewing) { stopPreview(); return }
            val playing = previewPlayer.startAlarm(settings?.alarmSoundPath)
            status = previewPlayer.soundRestriction() ?: if (!playing) "未能播放，请重新选择铃声后试听。" else null
            previewing = true
            previewJob = scope.launch {
                delay(5_000)
                previewPlayer.stop()
                previewing = false
                previewJob = null
            }
        }
        val chooseAudio = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            pendingAudio = uri?.toString()
        }
        LaunchedEffect(pendingAudio, settings != null) {
            val uri = pendingAudio?.toUri() ?: return@LaunchedEffect
            if (settings == null) return@LaunchedEffect
            pendingAudio = null
            if (canConfigure()) {
                stopPreview(); configurationBusy = true
                importJob = scope.launch {
                    var importedPath: String? = null
                    var committed = false
                    try {
                        val imported = soundImporter.importSound(uri)
                        importedPath = imported.path
                        // 设置事务和结果标记不可被生命周期取消拆开，提交后才清理旧铃声。
                        withContext(NonCancellable) {
                            store.setAlarmSound(imported.path, imported.displayName)
                            committed = true
                            soundImporter.discard(settings.alarmSoundPath)
                        }
                        status = "已保存本地铃声，睡前请试听确认音量。"
                    } catch (error: CancellationException) { throw error }
                    catch (error: AlarmSoundImportException) { status = error.message }
                    catch (_: Exception) { status = if (committed) "铃声已保存，旧文件清理未完成。" else "铃声未能导入，原设置仍然保留。" }
                    finally {
                        if (!committed && importedPath != null) withContext(NonCancellable) { soundImporter.discard(importedPath) }
                        configurationBusy = false
                    }
                }
            }
        }
        fun beginGuard() {
            if (configurationBusy || busy || GuardRuntime.state.value.starting || GuardRuntime.state.value.running) return
            stopPreview()
            readinessVersion++
            if (readPreparation(previewPlayer).missing > 0) { permissionsVisible = true; return }
            permissionsVisible = false
            try {
                GuardService.arm(this@MainActivity)
                status = null
            } catch (_: RuntimeException) { status = "无法启动守护，请检查通知和后台运行权限后重试。" }
        }

        DisposableEffect(lifecycle) {
            val observer = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) readinessVersion++
                if (event == Lifecycle.Event.ON_STOP) {
                    if (currentChallenge || page == Page.STOP) GuardRuntime.onVerificationLeft()
                    editJob?.cancel(); editJob = null
                    importJob?.cancel(); importJob = null
                    stopPreview()
                    // 离开敏感设置页即清除候选值，避免后台保留旧 PIN。
                    if (page != Page.HOME) resetPage()
                }
            }
            lifecycle.addObserver(observer)
            onDispose { lifecycle.removeObserver(observer); stopPreview() }
        }
        DisposableEffect(page, challenge) {
            if (page != Page.HOME || challenge) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
            onDispose { }
        }
        // 独立确认层接管时丢弃旧关闭页，报警确认后回到首页，不残留先前错误。
        LaunchedEffect(challenge) {
            if (challenge) {
                resetPage()
                settingsTab = null
                permissionsVisible = false
                stopPreview()
            }
        }
        LaunchedEffect(runtime.running, runtime.pinError, settings?.wasGuarding) {
            if (page == Page.STOP && runtime.pinError != null) pinError = runtime.pinError
            if (page == Page.STOP && settings?.wasGuarding == false && !runtime.running) {
                resetPage(); status = "守护已结束，白天照常使用指纹。"
            }
        }
        BackHandler(enabled = page != Page.HOME || challenge) {
            if (!challenge && !busy && !runtime.checking) resetPage()
        }

        NightGuardTheme(dark) {
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                when {
                    challenge -> GuardChallengeScreen(runtime, GuardRuntime::onInputStarted, GuardRuntime::confirm)
                    settingsUi.error != null || settings == null || homeState == null -> Box(
                        Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp), contentAlignment = Alignment.Center,
                    ) {
                        Column(Modifier.widthIn(max = 360.dp), horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            if (settingsUi.error == null) {
                                CircularProgressIndicator(Modifier.size(32.dp))
                                Text("正在读取守护设置")
                            } else {
                                Text("暂时无法读取设置", style = MaterialTheme.typography.titleLarge)
                                Text("请保留应用数据，稍后可重新读取。", style = MaterialTheme.typography.bodyMedium)
                                Button(onClick = model::reload) { Text("重新读取") }
                            }
                        }
                    }
                    page == Page.HOME -> HomeScreen(
                        state = homeState,
                        onThemeToggle = { scope.launch { try { store.setTheme(!dark) } catch (e: CancellationException) { throw e } catch (_: Exception) { status = "主题保存失败，请重试。" } } },
                        onStart = {
                            when {
                                settings.wasGuarding && !runtime.running -> showPin(Page.STOP)
                                !settings.pinSet -> showPin(Page.SETUP)
                                else -> beginGuard()
                            }
                        },
                        onStop = { showPin(Page.STOP) },
                        onSetupPin = { if (canConfigure()) showPin(Page.SETUP) },
                        onOpenSettings = { showSettings(SettingsTab.RULES) },
                        onOpenSound = { showSettings(SettingsTab.SOUND) },
                        onPreviewAlarm = ::previewSound,
                        onPermissions = ::showPreparation,
                    )
                    else -> PinScreen(
                        title = when (page) {
                            Page.SETUP -> "设置你的专用 PIN"
                            Page.SETUP_CONFIRM -> "再输入一次 PIN"
                            Page.STOP -> if (homeState.interrupted) "确认中断记录" else "结束本晚守护"
                            Page.CHANGE_OLD -> "先验证原 PIN"
                            Page.CHANGE_NEW -> "设置新的 PIN"
                            Page.CHANGE_CONFIRM -> "再输入一次新 PIN"
                            else -> "输入 PIN"
                        },
                        subtitle = when (page) {
                            Page.STOP -> if (homeState.interrupted) "上次服务已停止。验证 PIN 后可重新开启。" else "输入 ${settings.pinLength} 位 PIN 结束本晚守护。"
                            Page.SETUP, Page.CHANGE_NEW -> "${requestedPinLength ?: settings.pinLength} 位数字，由你决定。请记牢。"
                            Page.SETUP_CONFIRM, Page.CHANGE_CONFIRM -> "再输一遍刚才设置的数字。"
                            else -> "请输入当前的应用专用 PIN。"
                        },
                        mode = when (page) { Page.STOP -> PinMode.STOP; Page.SETUP -> PinMode.SETUP; Page.SETUP_CONFIRM -> PinMode.CONFIRM; else -> PinMode.CHANGE },
                        error = pinError, busy = busy || runtime.checking,
                        pinLength = if (page in listOf(Page.CHANGE_NEW, Page.CHANGE_CONFIRM)) requestedPinLength ?: settings.pinLength else settings.pinLength,
                        attemptsNote = if (page == Page.STOP && runtime.running)
                            "还可输错 ${(runtime.guard.maxAttempts - runtime.guard.failedAttempts).coerceAtLeast(0)} 次，达到上限立即报警" else null,
                        onCancel = { if (!busy && !runtime.checking) resetPage() },
                        onSubmit = { entered ->
                            if (!busy) editJob = scope.launch {
                                busy = true; pinError = null
                                try {
                                    when (page) {
                                        Page.SETUP -> { candidatePin = entered; page = Page.SETUP_CONFIRM }
                                        Page.SETUP_CONFIRM -> if (entered == candidatePin) {
                                            store.createPin(entered); resetPage(); status = "PIN 已设置。准备好后，点开始守护。"
                                        } else {
                                            candidatePin = ""; page = Page.SETUP
                                            pinError = "两次 PIN 不一致，请重新设置"
                                        }
                                        Page.STOP -> if (runtime.running) GuardRuntime.stopWithPin(entered)
                                            else if (store.verifyPin(entered)) {
                                                store.saveGuardState(GuardState()); resetPage(); status = "已确认中断记录，可重新开始守护。"
                                            } else pinError = "PIN 不正确，请再试一次"
                                        Page.CHANGE_OLD -> if (store.verifyPin(entered)) { previousPin = entered; page = Page.CHANGE_NEW }
                                            else pinError = "原 PIN 不正确"
                                        Page.CHANGE_NEW -> { candidatePin = entered; page = Page.CHANGE_CONFIRM }
                                        Page.CHANGE_CONFIRM -> if (entered == candidatePin) {
                                            if (store.changePin(previousPin, entered)) { resetPage(); status = "PIN 已更新。" }
                                            else { resetPage(); status = "PIN 校验失败，原 PIN 仍然有效。" }
                                        } else {
                                            candidatePin = ""; page = Page.CHANGE_NEW
                                            pinError = "两次 PIN 不一致，请重新设置"
                                        }
                                        else -> Unit
                                    }
                                } catch (e: CancellationException) { throw e }
                                catch (limit: PinThrottledException) { pinError = limit.message }
                                catch (_: Exception) { pinError = "安全设置暂不可用，请重试；不要清除应用数据。" }
                                finally { busy = false }
                            }
                        },
                    )
                }
                if (settingsTab != null && settings != null && homeState != null && !challenge) GuardSettingsSheet(
                    state = homeState, tab = requireNotNull(settingsTab), onTabChange = ::showSettings,
                    onChangePinLength = { length ->
                        if (canConfigure() && length != settings.pinLength) {
                            if (settings.pinSet) { requestedPinLength = length; showPin(Page.CHANGE_OLD) }
                            else changeConfiguration { store.setPinLength(length) }
                        }
                    },
                    onChangeAttempts = { value -> changeConfiguration { store.setMaxAttempts(value) } },
                    onChangeSeconds = { value -> changeConfiguration { store.setConfirmationSeconds(value) } },
                    onChangeBackground = { value -> changeConfiguration { store.setBackgroundSeconds(value) } },
                    onPickSound = { if (canConfigure()) { stopPreview(); chooseAudio.launch(arrayOf("audio/*")) } },
                    onPreviewSound = ::previewSound,
                    onResetSound = {
                        stopPreview()
                        changeConfiguration {
                            withContext(NonCancellable) {
                                store.resetAlarmSound()
                                soundImporter.discard(settings.alarmSoundPath)
                            }
                            status = "已恢复内置铃声。"
                        }
                    },
                    onChangePin = {
                        if (canConfigure()) {
                            requestedPinLength = settings.pinLength
                            showPin(if (settings.pinSet) Page.CHANGE_OLD else Page.SETUP)
                        }
                    },
                    onPermissions = ::showPreparation,
                    onDismiss = { settingsTab = null; stopPreview() },
                )
                if (permissionsVisible && !challenge) PermissionsDialog(
                    preparation = preparation,
                    canStart = homeState?.let { it.pinSet && !it.settingsLocked && !it.configurationBusy } == true,
                    onStart = ::beginGuard,
                    onRefresh = { readinessVersion++ },
                    onDismiss = { permissionsVisible = false; readinessVersion++ },
                    onNotifications = {
                        when {
                            preparation.notifications == NotificationStatus.PERMISSION && !openNotificationSettings ->
                                requestNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                            preparation.notifications == NotificationStatus.CHANNEL -> openSettings(Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                                .putExtra(Settings.EXTRA_APP_PACKAGE, packageName).putExtra(Settings.EXTRA_CHANNEL_ID, GuardService.CHANNEL))
                            else -> openSettings(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
                        }
                    },
                    onOverlay = { openSettings(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, "package:$packageName".toUri())) },
                    onLock = { openSettings(Intent(Settings.ACTION_SECURITY_SETTINGS)) },
                    onSound = { openSettings(Intent(Settings.ACTION_SOUND_SETTINGS)) },
                    onBattery = { openSettings(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:$packageName".toUri())) },
                )
            }
        }
    }

    /** 开启前重新查询同一组系统条件，准备页与服务启动入口共用判定。 */
    private fun readPreparation(player: AlarmPlayer): GuardPreparation {
        val manager = getSystemService(NotificationManager::class.java)
        val notificationStatus = when {
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED -> NotificationStatus.PERMISSION
            !manager.areNotificationsEnabled() -> NotificationStatus.APP
            manager.getNotificationChannel(GuardService.CHANNEL)?.importance == NotificationManager.IMPORTANCE_NONE -> NotificationStatus.CHANNEL
            else -> NotificationStatus.READY
        }
        return GuardPreparation(notificationStatus, Settings.canDrawOverlays(this),
            getSystemService(KeyguardManager::class.java).isDeviceSecure, player.soundRestriction())
    }

    private fun openSettings(intent: Intent) {
        try { startActivity(intent) } catch (_: android.content.ActivityNotFoundException) {
            startActivity(Intent(Settings.ACTION_SETTINGS))
        }
    }
}

private enum class NotificationStatus { PERMISSION, APP, CHANNEL, READY }

private data class GuardPreparation(
    val notifications: NotificationStatus, val overlay: Boolean, val secureLock: Boolean, val soundIssue: String?,
) {
    val pending = buildList {
        if (!secureLock) add("系统锁屏")
        if (notifications != NotificationStatus.READY) add("守护通知")
        if (!overlay) add("悬浮确认层")
        if (soundIssue != null) add("闹钟声音")
    }
    val missing get() = pending.size
}

/** 首次准备页集中展示真正需要的权限与真机检查项。 */
@Composable
private fun PermissionsDialog(
    preparation: GuardPreparation, canStart: Boolean, onStart: () -> Unit, onRefresh: () -> Unit,
    onDismiss: () -> Unit, onNotifications: () -> Unit, onOverlay: () -> Unit,
    onLock: () -> Unit, onSound: () -> Unit, onBattery: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("睡前准备", style = MaterialTheme.typography.headlineSmall) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(if (preparation.missing == 0) "系统设置已就绪" else "还有 ${preparation.missing} 项待处理，点击可前往设置。",
                    style = MaterialTheme.typography.bodyMedium)
                PreparationRow("系统锁屏", if (preparation.secureLock) "已设置安全锁屏" else "请设置系统密码或图案",
                    preparation.secureLock, onLock)
                PreparationRow("守护通知", when (preparation.notifications) {
                    NotificationStatus.READY -> "已开启"
                    NotificationStatus.CHANNEL -> "守护通知类别已关闭"
                    else -> "需要允许通知"
                }, preparation.notifications == NotificationStatus.READY, onNotifications)
                PreparationRow("悬浮确认层", if (preparation.overlay) "已允许" else "需要允许显示在其他应用上层",
                    preparation.overlay, onOverlay)
                PreparationRow("警报声音", preparation.soundIssue ?: "闹钟通道可用，请试听确认响度",
                    preparation.soundIssue == null, onSound)
                HorizontalDivider()
                TextButton(onClick = onBattery) { Text("后台运行设置") }
            }
        },
        confirmButton = {
            when {
                preparation.missing == 0 && canStart -> Button(onClick = onStart) { Text("开始守护") }
                preparation.missing == 0 -> TextButton(onClick = onDismiss) { Text("完成") }
                else -> TextButton(onClick = onRefresh) { Text("重新检查") }
            }
        },
        dismissButton = { if (preparation.missing > 0 || canStart) TextButton(onClick = onDismiss) { Text("返回") } },
    )
}

/** 显示一项真实系统状态，并提供对应的设置入口。 */
@Composable
private fun PreparationRow(title: String, detail: String, ready: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(onClick = onClick, shape = MaterialTheme.shapes.small, color = colors.surfaceContainerLow) {
        Row(Modifier.fillMaxWidth().heightIn(min = 54.dp).padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(if (ready) Icons.Outlined.CheckCircle else Icons.Outlined.RadioButtonUnchecked, null,
                Modifier.size(20.dp), tint = if (ready) colors.primary else colors.onSurfaceVariant)
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(detail, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
            Icon(Icons.Outlined.ChevronRight, null, Modifier.size(17.dp), tint = colors.onSurfaceVariant)
        }
    }
}
