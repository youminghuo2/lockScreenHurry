package cn.lockscreen.hurry.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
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
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DarkMode
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.LightMode
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.NightsStay
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import cn.lockscreen.hurry.core.GuardPhase

/** 首页仅接收可公开的展示状态，守护生命周期仍由业务层拥有。 */
data class HomeUiState(
    val dark: Boolean,
    val pinSet: Boolean,
    val phase: GuardPhase,
    val pendingSetup: List<String>,
    val statusMessage: String? = null,
    val interrupted: Boolean = false,
    val starting: Boolean = false,
    val confirmationSeconds: Int = 6,
    val alarmSoundName: String = "内置铃声",
    val configurationBusy: Boolean = false,
    val pinLength: Int = 4,
    val maxAttempts: Int = 3,
    val backgroundSeconds: Int = 5,
    val motionEnabled: Boolean = true,
    val customSound: Boolean = false,
    val previewing: Boolean = false,
) {
    val active get() = phase != GuardPhase.DISARMED
    val settingsLocked get() = active || interrupted || starting
    val missingRequirements get() = pendingSetup.size
}

private data class HomeCopy(val status: String, val title: String, val detail: String)

/** 首页标题始终对应真实服务阶段，中断记录需单独确认。 */
private fun HomeUiState.overview(): HomeCopy = when (phase) {
    GuardPhase.WAITING_FOR_LOCK -> HomeCopy("等待锁屏", "请锁定手机", "系统锁定后，守护开始生效。")
    GuardPhase.ARMED -> HomeCopy("守护中", "手机已设防", "下次解锁后，请在 ${confirmationSeconds} 秒内开始输入 PIN。")
    GuardPhase.VERIFIED -> HomeCopy("本次已确认", "今晚继续守护", "可以继续使用手机，再次锁屏后重新设防。")
    GuardPhase.CHALLENGE -> HomeCopy("等待验证", "请确认身份", "请输入专用 PIN，倒计时正在进行。")
    GuardPhase.ALARM -> HomeCopy("正在报警", "请验证 PIN", "输入正确 PIN 停止本次提醒。")
    GuardPhase.DISARMED -> when {
        starting -> HomeCopy("正在开启", "启动守护中", "正在读取本晚的验证规则。")
        interrupted -> HomeCopy("守护已中断", "确认上次守护", "服务已停止。验证 PIN 后可重新开启。")
        !pinSet -> HomeCopy("首次使用", "设置专用 PIN", "选一个 ${pinLength} 位数字密码，解锁手机后用它确认身份。")
        missingRequirements > 0 -> HomeCopy("尚未开启", "还需 ${missingRequirements} 项设置", "请检查${pendingSetup.joinToString("、")}。")
        else -> HomeCopy("尚未开启", "睡前准备就绪", "开启后锁屏，下次解锁需输入 PIN。")
    }
}

/** 展示夜间守护状态、主操作及可展开设置，适配小窗口和系统大字体。 */
@Composable
fun HomeScreen(
    state: HomeUiState,
    onThemeToggle: () -> Unit,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onSetupPin: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenSound: () -> Unit,
    onPermissions: () -> Unit,
    onPreviewAlarm: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    CalmBackground(Modifier.fillMaxSize()) {
        BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()) {
            val wide = maxWidth >= 720.dp && LocalDensity.current.fontScale < 1.5f
            Column(
                Modifier.align(Alignment.TopCenter).widthIn(max = if (wide) 900.dp else 540.dp).fillMaxWidth()
                    .verticalScroll(rememberScrollState()).padding(horizontal = if (maxWidth < 360.dp) 14.dp else 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    ThemePill(state.dark, onThemeToggle)
                    Text("夜间守护", Modifier.weight(1f).padding(start = 12.dp), style = MaterialTheme.typography.titleLarge)
                    Surface(onClick = onOpenSettings, shape = CircleShape, color = colors.surfaceContainerLowest,
                        border = BorderStroke(1.dp, colors.outlineVariant)) {
                        Row(Modifier.heightIn(min = 48.dp).padding(horizontal = 14.dp), Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Outlined.Tune, null, Modifier.size(19.dp))
                            Text("设置", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
                if (wide) {
                    Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                        Column(Modifier.weight(1f)) { GuardOverview(state, onStart, onStop, onSetupPin, onPermissions) }
                        Column(Modifier.weight(1f)) { HomeDetails(state, onOpenSettings, onOpenSound, onPermissions, onPreviewAlarm) }
                    }
                } else {
                    GuardOverview(state, onStart, onStop, onSetupPin, onPermissions)
                    HomeDetails(state, onOpenSettings, onOpenSound, onPermissions, onPreviewAlarm)
                }
            }
        }
    }
}

/** 状态卡把当前阶段、下一步和主按钮放在一起。 */
@Composable
private fun GuardOverview(state: HomeUiState, onStart: () -> Unit, onStop: () -> Unit, onSetup: () -> Unit, onPrepare: () -> Unit) {
    val copy = state.overview()
    val colors = MaterialTheme.colorScheme
    val action = when {
        state.active -> "结束本晚守护"
        state.starting -> "正在开启…"
        state.interrupted -> "验证 PIN，重新准备"
        !state.pinSet -> "设置我的 PIN"
        state.missingRequirements > 0 -> "完成守护准备"
        else -> "开始守护"
    }
    val onAction = when {
        state.active -> onStop
        state.interrupted -> onStart
        !state.pinSet -> onSetup
        state.missingRequirements > 0 -> onPrepare
        else -> onStart
    }
    Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(26.dp)).background(Brush.linearGradient(
        if (state.dark) listOf(Color(0xFF182947), Color(0xFF263D64)) else listOf(Color(0xFF192E58), Color(0xFF325888)),
    ))) {
        Canvas(Modifier.matchParentSize()) {
            val w = size.width
            val h = size.height
            val ridge = Path().apply {
                moveTo(0f, .82f * h)
                cubicTo(.36f * w, .79f * h, .55f * w, .43f * h, w, .59f * h)
                lineTo(w, h); lineTo(0f, h); close()
            }
            drawPath(ridge, Color(0xFF93B7E6).copy(alpha = .10f))
            val near = Path().apply {
                moveTo(0f, .91f * h)
                cubicTo(.39f * w, .66f * h, .68f * w, .93f * h, w, .57f * h)
                lineTo(w, h); lineTo(0f, h); close()
            }
            drawPath(near, Color(0xFF101F3B).copy(alpha = .24f))
            drawCircle(Color(0xFFBBD5F4), 1.4.dp.toPx(), Offset(.59f*w, .13f*h))
            drawCircle(Color(0xFFBBD5F4).copy(alpha=.65f), 1.dp.toPx(), Offset(.91f*w, .19f*h))
        }
        Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                        val dot = when {
                            state.interrupted || state.phase == GuardPhase.ALARM -> Color(0xFFFFBCB8)
                            state.active -> Color(0xFF8EE0C8)
                            else -> Color(0xFFB2CEE9)
                        }
                        Box(Modifier.size(7.dp).background(dot, CircleShape))
                        Text(copy.status, style = MaterialTheme.typography.labelMedium, color = Color(0xFFD6E4F6))
                    }
                    Text(copy.title, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall,
                        color = Color.White, fontWeight = FontWeight.SemiBold)
                    Text(copy.detail, style = MaterialTheme.typography.bodyMedium, color = Color(0xFFDCE7F6))
                }
                if (LocalDensity.current.fontScale <= 1.4f) {
                    GuardHeroArt(state.active, Modifier.size(92.dp), confirmed = state.phase == GuardPhase.VERIFIED,
                        motionEnabled = state.motionEnabled)
                }
            }
            GuardActionButton(action, if (state.active || !state.pinSet) Icons.Outlined.Lock else Icons.Outlined.NightsStay,
                onClick = onAction, secondary = state.active, enabled = !state.starting && !state.configurationBusy)
        }
    }
    state.statusMessage?.takeIf { it.isNotBlank() }?.let {
        Text(it, Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp),
            style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
    }
}

/** 展示本晚生效的数值、铃声与准备入口，详细计时说明按需展开。 */
@Composable
private fun HomeDetails(state: HomeUiState, onRules: () -> Unit, onSound: () -> Unit, onPrepare: () -> Unit, onPreview: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    var expanded by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Surface(onClick = onRules, shape = RoundedCornerShape(20.dp), color = colors.surfaceContainerLowest,
            border = BorderStroke(1.dp, colors.outlineVariant)) {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("本晚规则", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    Text("${state.pinLength} 位 PIN", style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
                    Icon(Icons.Outlined.ChevronRight, null, Modifier.size(16.dp), tint = colors.onSurfaceVariant)
                }
                HorizontalDivider(color = colors.outlineVariant)
                val values = listOf("开始输入" to "${state.confirmationSeconds} 秒", "输错报警" to "${state.maxAttempts} 次", "离开验证" to "${state.backgroundSeconds} 秒")
                if (LocalDensity.current.fontScale > 1.4f) {
                    values.forEach { (label, value) ->
                        Row {
                            Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                            Text(value, style = MaterialTheme.typography.titleMedium)
                        }
                    }
                } else {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        values.forEach { (label, value) ->
                            Column(Modifier.weight(1f)) {
                                Text(value, style = MaterialTheme.typography.titleLarge, color = colors.primary)
                                Text(label, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        }
        GuardSettingsRow(state.alarmSoundName, onSound, onPreview, !state.settingsLocked && !state.configurationBusy, state.previewing)
        if (!state.settingsLocked && (!state.pinSet || state.missingRequirements == 0)) {
            SheetActionRow("睡前准备", if (state.missingRequirements == 0) "系统设置已就绪" else "${state.missingRequirements} 项待处理",
                if (state.missingRequirements == 0) Icons.Outlined.Check else Icons.Outlined.RadioButtonUnchecked, true, onPrepare)
        }
        Surface(onClick = { expanded = !expanded }, shape = RoundedCornerShape(14.dp), color = Color.Transparent) {
            Column(Modifier.fillMaxWidth().animateContentSize().padding(horizontal = 4.dp)) {
                Row(Modifier.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("解锁后如何报警", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                    Icon(if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, null, Modifier.size(19.dp))
                }
                if (expanded) Text("解锁后 ${state.confirmationSeconds} 秒没有输入就报警。首次输入可补足 ${if (state.pinLength == 6) 15 else 10} 秒。完整输错后最多再等 ${state.confirmationSeconds} 秒，累计 ${state.maxAttempts} 次立即报警。\n\n离开验证最多再等 ${state.backgroundSeconds} 秒，已有期限更早时按更早的时间。正确 PIN 停止本次提醒，下一次锁屏后继续守护。",
                    Modifier.padding(bottom = 12.dp), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
            }
        }
    }
}

/** 用目标外观文字和弹性胶囊提供一键浅深切换。 */
// 已确认稿仅保留左上圆形图标；目标外观通过无障碍描述表达。
@Composable
private fun ThemePill(dark: Boolean, onToggle: () -> Unit) {
    LiquidGlass(Modifier.size(48.dp).semantics { contentDescription = if (dark) "切换浅色外观" else "切换深色外观" },
        radius = 24.dp, onClick = onToggle) {
        AnimatedContent(targetState = dark, label = "themeSymbol", modifier = Modifier.align(Alignment.Center)) { night ->
            Icon(if (night) Icons.Outlined.LightMode else Icons.Outlined.DarkMode, null,
                Modifier.size(24.dp), MaterialTheme.colorScheme.primary)
        }
    }
}

/** 将设置动作合并成完整可点按的一行，避免图标成为过小的独立触控目标。 */
@Composable
private fun GuardSettingsRow(soundName: String, onOpen: () -> Unit, onPreview: () -> Unit, enabled: Boolean, previewing: Boolean) {
    val colors = MaterialTheme.colorScheme
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp), color = colors.surfaceContainerLowest,
        border = BorderStroke(1.dp, colors.outlineVariant)) {
        Row(Modifier.padding(horizontal = 10.dp, vertical = 7.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            Surface(onClick = onOpen, color = Color.Transparent, modifier = Modifier.weight(1f)) {
                Row(Modifier.padding(vertical = 10.dp, horizontal = 5.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
                    Icon(Icons.AutoMirrored.Outlined.VolumeUp, null, Modifier.size(23.dp), colors.primary)
                    Column(Modifier.weight(1f)) {
                        Text("报警声音", style = MaterialTheme.typography.titleMedium)
                        Text(soundName, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            LiquidGlass(radius = 24.dp, enabled = enabled, onClick = onPreview, modifier = Modifier.heightIn(min = 48.dp)) {
                Row(Modifier.padding(horizontal = 12.dp, vertical = 14.dp), Arrangement.spacedBy(4.dp), Alignment.CenterVertically) {
                    Icon(if (previewing) Icons.Outlined.Close else Icons.Outlined.PlayArrow, null, Modifier.size(16.dp), colors.primary)
                    Text(if (previewing) "停止" else "试听", style = MaterialTheme.typography.labelMedium, color = colors.primary)
                }
            }
        }
    }
}
