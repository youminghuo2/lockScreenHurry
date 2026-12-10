package cn.lockscreen.hurry.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.GppBad
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.Password
import androidx.compose.material.icons.outlined.PhonelinkLock
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Restore
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SliderState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import kotlin.math.roundToInt

enum class SettingsTab(val label: String) { RULES("验证规则"), SOUND("报警声音") }

/** 用一体玻璃面板展示所有偏好，守护期间保留可读内容并锁定配置动作。 */
@Composable
fun GuardSettingsSheet(
    state: HomeUiState,
    onChangePinLength: (Int) -> Unit,
    onChangeAttempts: (Int) -> Unit,
    onChangeSeconds: (Int) -> Unit,
    onChangeBackground: (Int) -> Unit,
    onPickSound: () -> Unit,
    onPreviewSound: () -> Unit,
    onResetSound: () -> Unit,
    onChangePin: () -> Unit,
    onPermissions: () -> Unit,
    onDismiss: () -> Unit,
    tab: SettingsTab,
    onTabChange: (SettingsTab) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val locked = state.settingsLocked
    val enabled = !locked && !state.configurationBusy
    val reveal = remember { Animatable(0f) }
    LaunchedEffect(Unit) { reveal.animateTo(1f, spring(0.76f, 270f)) }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        val dialogView = LocalView.current
        val dialogWindow = (dialogView.parent as? DialogWindowProvider)?.window
        DisposableEffect(dialogWindow, state.dark) {
            // Dialog 拥有独立窗口，系统栏图标必须跟随当前面板外观，离开时恢复该窗口原值。
            val insets = dialogWindow?.let { WindowCompat.getInsetsController(it, dialogView) }
            val previousStatus = insets?.isAppearanceLightStatusBars
            val previousNavigation = insets?.isAppearanceLightNavigationBars
            insets?.isAppearanceLightStatusBars = !state.dark
            insets?.isAppearanceLightNavigationBars = !state.dark
            onDispose {
                if (previousStatus != null) insets.isAppearanceLightStatusBars = previousStatus
                if (previousNavigation != null) insets.isAppearanceLightNavigationBars = previousNavigation
            }
        }
        BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 10.dp, vertical = 10.dp), contentAlignment = Alignment.BottomCenter) {
            Surface(Modifier.align(if (maxWidth >= 720.dp) Alignment.Center else Alignment.BottomCenter)
                .widthIn(max = 540.dp).fillMaxWidth().height(maxHeight.coerceAtMost(600.dp))
                .graphicsLayer { translationY = (1f - reveal.value) * 50.dp.toPx(); alpha = reveal.value.coerceIn(0f, 1f) },
                shape = RoundedCornerShape(26.dp), color = colors.surfaceContainerLowest) {
                Column(Modifier.padding(horizontal = 18.dp, vertical = 10.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("守护设置", Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.headlineSmall)
                        Box(Modifier.size(28.dp), contentAlignment = Alignment.Center) {
                            if (state.configurationBusy) CircularProgressIndicator(
                                Modifier.size(16.dp).semantics { contentDescription = "正在保存设置" }, strokeWidth = 2.dp)
                        }
                        Surface(onClick = onDismiss, shape = CircleShape, color = colors.surfaceContainerLow) {
                            Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) { Icon(Icons.Outlined.Close, "关闭设置", Modifier.size(21.dp)) }
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    Row(Modifier.fillMaxWidth().background(colors.surfaceContainerLow, RoundedCornerShape(15.dp)).padding(3.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        SettingsTab.entries.forEach { item ->
                            val current = tab == item
                            Surface(onClick = { if (!current) onTabChange(item) }, modifier = Modifier.weight(1f).semantics { selected = current },
                                shape = RoundedCornerShape(12.dp), color = if (current) colors.primaryContainer else Color.Transparent) {
                                Box(Modifier.heightIn(min = 48.dp).padding(5.dp), contentAlignment = Alignment.Center) {
                                    Text(item.label, style = MaterialTheme.typography.labelLarge,
                                        color = if (current) colors.onPrimaryContainer else colors.onSurfaceVariant)
                                }
                            }
                        }
                    }
                    val ruleScroll = rememberScrollState()
                    val soundScroll = rememberScrollState()
                    Column(Modifier.weight(1f, fill = false).verticalScroll(if (tab == SettingsTab.RULES) ruleScroll else soundScroll)
                        .padding(vertical = 14.dp)) {
                        if (locked) {
                            Text(if (state.interrupted) "先确认上次中断记录，再修改设置。" else "结束本晚守护后可修改这些设置。",
                                style = MaterialTheme.typography.bodyMedium, color = colors.primary)
                            Spacer(Modifier.height(12.dp))
                        }
                        state.statusMessage?.let {
                            Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodyMedium,
                                color = colors.onSurfaceVariant)
                            Spacer(Modifier.height(12.dp))
                        }
                        if (tab == SettingsTab.RULES) {
                            SettingLabel("专用 PIN", "手机解锁后使用的独立密码", Icons.Outlined.Password)
                            Spacer(Modifier.height(11.dp))
                            SelectionPills(listOf(4, 6), state.pinLength, { "${it} 位" }, enabled, onChangePinLength, dimmed = locked)
                            Spacer(Modifier.height(19.dp))
                            SettingLabel("输错几次报警", "输错后最多再等 ${state.confirmationSeconds} 秒，达到次数立即报警", Icons.Outlined.GppBad)
                            Spacer(Modifier.height(11.dp))
                            SelectionPills((1..5).toList(), state.maxAttempts, { it.toString() }, enabled, onChangeAttempts, dimmed = locked)
                            SettingDivider()
                            DurationSetting("开始输入时间", "解锁后多久内开始输入", state.confirmationSeconds,
                                "开始输入时间，3 到 30 秒", Icons.Outlined.Timer, enabled, onChangeSeconds, dimmed = locked)
                            Text("第一位输入后，余量至少补足 ${if (state.pinLength == 6) 15 else 10} 秒，仅一次。删除或重输不续时。",
                                Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                            SettingDivider()
                            DurationSetting("离开验证后", "切后台或锁屏，最多等待多久", state.backgroundSeconds,
                                "后台报警时间，3 到 30 秒", Icons.Outlined.PhonelinkLock, enabled, onChangeBackground, presets = listOf(3, 5, 10, 15), dimmed = locked)
                            Text("Home 不会解除验证。确认层离开前台后按较早期限报警，返回不重置。",
                                Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                            SettingDivider()
                            SheetActionRow(if (state.pinSet) "更改 PIN" else "设置 PIN", "当前为 ${state.pinLength} 位数字", Icons.Outlined.Lock, enabled, onChangePin, dimmed = locked)
                        } else {
                            SettingLabel("当前铃声", "导入手机中的音频，最大 30 MiB", Icons.AutoMirrored.Outlined.VolumeUp)
                            Spacer(Modifier.height(11.dp))
                            LiquidGlass(Modifier.fillMaxWidth(), radius = 22.dp, onClick = onPickSound, enabled = enabled, dimmed = locked) {
                                Row(Modifier.padding(15.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
                                    Icon(Icons.Outlined.MusicNote, null, Modifier.size(23.dp), colors.primary)
                                    Column(Modifier.weight(1f)) {
                                        Text(state.alarmSoundName, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                        Text("选择手机里的音乐或铃声", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                                    }
                                    Icon(Icons.AutoMirrored.Outlined.ArrowForward, null, Modifier.size(19.dp), colors.onSurfaceVariant)
                                }
                            }
                            Spacer(Modifier.height(10.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                                SmallGlassAction(if (state.previewing) "停止试听" else "试听 5 秒",
                                    if (state.previewing) Icons.Outlined.Close else Icons.Outlined.PlayArrow,
                                    enabled, onPreviewSound, Modifier.weight(1f), dimmed = locked)
                                SmallGlassAction("恢复内置", Icons.Outlined.Restore, enabled && state.customSound, onResetSound,
                                    Modifier.weight(1f), dimmed = locked || !state.customSound)
                            }
                            Text("警报按闹钟音量从曲首循环播放。来电静音时也可以试听。",
                                Modifier.padding(top = 10.dp), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                            SettingDivider()
                            SheetActionRow("睡前准备", "检查闹钟音量与系统权限", Icons.Outlined.Security, enabled, onPermissions, dimmed = locked)
                        }
                    }
                }
            }
        }
    }
}

/** 在玻璃分组内展示带图标的设置标题与辅助说明。 */
@Composable
private fun SettingLabel(title: String, note: String, icon: ImageVector) {
    val colors = MaterialTheme.colorScheme
    Row(horizontalArrangement = Arrangement.spacedBy(11.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(23.dp), colors.primary)
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(note, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        }
    }
}

/** 以同色选中玻璃胶囊表示离散配置，每项保留至少 48dp 触控高度。 */
@Composable
private fun SelectionPills(options: List<Int>, selected: Int, label: (Int) -> String, enabled: Boolean, onSelect: (Int) -> Unit, dimmed: Boolean = !enabled) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(if (options.size == 5) 4.dp else 6.dp)) {
        options.forEach { option ->
            LiquidGlass(Modifier.weight(1f).heightIn(min = 48.dp).semantics { this.selected = selected == option },
                radius = 24.dp, primary = selected == option, enabled = enabled, dimmed = dimmed, onClick = { onSelect(option) }) {
                Text(label(option), Modifier.align(Alignment.Center).padding(horizontal = 3.dp, vertical = 12.dp), style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

/** 用逐秒滑杆和常用胶囊选项设置下一次守护的确认时间。 */
// 统一面板即时保存：拖动完成才提交，避免每一帧写入 DataStore。
@Composable
private fun DurationSetting(title: String, note: String, seconds: Int, description: String, icon: ImageVector, enabled: Boolean, onChange: (Int) -> Unit, presets: List<Int> = listOf(3, 6, 10, 15), dimmed: Boolean = !enabled) {
    val colors = MaterialTheme.colorScheme
    val sliderColors = SliderDefaults.colors(thumbColor = colors.primary, activeTrackColor = colors.primary,
        inactiveTrackColor = colors.onSurfaceVariant.copy(alpha = .18f))
    // 保存期间仍禁用拖动，但保留原配色，避免滑杆与整组胶囊一起闪灰。
    val stableSliderColors = if (dimmed) sliderColors else sliderColors.copy(
        disabledThumbColor = sliderColors.thumbColor,
        disabledActiveTrackColor = sliderColors.activeTrackColor,
        disabledActiveTickColor = sliderColors.activeTickColor,
        disabledInactiveTrackColor = sliderColors.inactiveTrackColor,
        disabledInactiveTickColor = sliderColors.inactiveTickColor,
    )
    val slider = remember(seconds) { SliderState(seconds.toFloat(), steps = 26, trackRange = 3f..30f) }
    LaunchedEffect(seconds, enabled) { if (enabled) slider.value = seconds.toFloat() }
    val selection = slider.value.roundToInt()
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) { SettingLabel(title, note, icon) }
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            AnimatedContent(selection, label = "selectedSeconds") { value ->
                Text(value.toString(), style = MaterialTheme.typography.displaySmall.copy(fontSize = 36.sp), color = colors.primary)
            }
            Text("秒", Modifier.padding(bottom = 5.dp), style = MaterialTheme.typography.bodySmall, color = colors.primary)
        }
    }
    Slider(state = slider, onValueChange = { slider.value = it }, onValueChangeFinished = { onChange(slider.value.roundToInt()) },
        enabled = enabled,
        modifier = Modifier.semantics { contentDescription = description },
        colors = stableSliderColors)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        presets.forEach { preset ->
            LiquidGlass(Modifier.weight(1f).heightIn(min = 48.dp), radius = 24.dp,
                primary = selection == preset, enabled = enabled, dimmed = dimmed, onClick = { slider.value = preset.toFloat(); onChange(preset) }) {
                Text("${preset} 秒", Modifier.align(Alignment.Center).padding(vertical = 13.dp), style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

/** 用淡分隔线区分设置主题，避免增加无意义的玻璃层数。 */
@Composable
private fun SettingDivider() {
    Spacer(Modifier.height(19.dp))
    HorizontalDivider(color = MaterialTheme.colorScheme.onSurface.copy(alpha = .1f))
    Spacer(Modifier.height(19.dp))
}

/** 展示当前铃声并提供本地导入、短时试听和恢复内置声音。 */
@Composable
private fun SmallGlassAction(text: String, icon: ImageVector, enabled: Boolean, onClick: () -> Unit, modifier: Modifier, dimmed: Boolean = !enabled) {
    LiquidGlass(modifier.heightIn(min = 48.dp), radius = 24.dp, enabled = enabled, dimmed = dimmed, onClick = onClick) {
        Row(Modifier.align(Alignment.Center).padding(horizontal = 8.dp, vertical = 12.dp), Arrangement.spacedBy(5.dp), Alignment.CenterVertically) {
            Icon(icon, null, Modifier.size(18.dp), MaterialTheme.colorScheme.primary)
            Text(text, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
        }
    }
}

/** 提供统一设置入口，禁用时不允许修改敏感配置。 */
@Composable
internal fun SheetActionRow(title: String, subtitle: String, icon: ImageVector, enabled: Boolean, onClick: () -> Unit, dimmed: Boolean = !enabled) {
    val colors = MaterialTheme.colorScheme
    Surface(onClick = onClick, enabled = enabled, modifier = Modifier.fillMaxWidth().graphicsLayer { alpha = if (dimmed) .60f else 1f },
        shape = RoundedCornerShape(18.dp), color = colors.surfaceContainerLowest, border = BorderStroke(1.dp, colors.outlineVariant)) {
        Row(Modifier.padding(15.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            Icon(icon, null, Modifier.size(23.dp), colors.primary)
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
            Icon(Icons.Outlined.ChevronRight, null, Modifier.size(20.dp), colors.onSurfaceVariant)
        }
    }
}
