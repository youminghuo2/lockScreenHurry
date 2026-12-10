package cn.lockscreen.hurry.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Backspace
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.password
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cn.lockscreen.hurry.core.GuardPhase
import cn.lockscreen.hurry.guard.RuntimeState
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.sin

enum class PinMode { SETUP, CONFIRM, CHALLENGE, ALARM, STOP, CHANGE }

/** 在悬浮层和应用内展示同一验证期限、剩余尝试次数和警报声音状态。 */
@Composable
fun GuardChallengeScreen(state: RuntimeState, onInputStarted: () -> Unit, onSubmit: (String) -> Unit) {
    val guard = state.guard
    val alarm = guard.phase == GuardPhase.ALARM
    key(state.inputResetVersion) {
        PinScreen(
            title = if (alarm) "正在报警" else "请确认身份",
            subtitle = if (alarm) "输入正确 PIN 停止本次提醒" else "输入 ${guard.pinLength} 位专用 PIN，继续使用手机",
            mode = if (alarm) PinMode.ALARM else PinMode.CHALLENGE,
            remainingMillis = state.remainingMillis, totalDurationMillis = guard.totalDurationMillis,
            error = state.pinError, busy = state.checking, pinLength = guard.pinLength,
            onInputStarted = onInputStarted, onSubmit = onSubmit,
            attemptsNote = if (alarm) null else "还可尝试 ${guard.maxAttempts - guard.failedAttempts} 次，达到上限立即报警",
            timerNote = when {
                alarm -> state.alarmSoundIssue
                guard.backgroundDeadlineElapsedRealtimeMillis != null -> "已触发离开计时，返回不会重置"
                guard.failedAttempts > 0 -> "请在剩余时间内重试，输错不会续时"
                guard.inputStarted -> "已补足输入时间，请在倒计时结束前完成。"
                else -> "首次输入可补足 ${if (guard.pinLength == 6) 15 else 10} 秒。"
            },
        )
    }
}

/** 展示专用 PIN 键盘；密码仅存于当前组合，第四位立即提交并清空。 */
// 现按用户选择支持 4/6 位：最后一位立即提交，首次输入通知业务层但不拥有续时逻辑。
@Composable
fun PinScreen(
    title: String,
    subtitle: String,
    mode: PinMode,
    remainingMillis: Long = 6000L,
    totalDurationMillis: Long = 6000L,
    error: String? = null,
    busy: Boolean = false,
    onSubmit: (String) -> Unit,
    onCancel: (() -> Unit)? = null,
    pinLength: Int = 4,
    onInputStarted: () -> Unit = {},
    attemptsNote: String? = null,
    timerNote: String? = null,
) {
    val colors = MaterialTheme.colorScheme
    // 不使用 rememberSaveable：PIN 不进入保存状态、持久化模型或 ViewModel。
    val length = if (pinLength == 6) 6 else 4
    val alarm = mode == PinMode.ALARM
    val entry = if (alarm || mode == PinMode.CHALLENGE) "unlock" else title
    var pin by remember(entry, length) { mutableStateOf("") }
    var submittedFlash by remember(entry, length) { mutableStateOf(false) }
    var submission by remember(entry, length) { mutableIntStateOf(0) }
    var errorDismissed by remember(entry, error, submission) { mutableStateOf(false) }
    val visibleError = error.takeUnless { errorDismissed }
    val dotColor by animateColorAsState(if (visibleError != null) colors.error else colors.primary, tween(100), label = "pinDotsColor")
    val currentSubmit by rememberUpdatedState(onSubmit)
    val currentInputStarted by rememberUpdatedState(onInputStarted)
    val shake = remember { Animatable(0f) }
    LaunchedEffect(submission) {
        if (submission > 0) {
            delay(130)
            submittedFlash = false
        }
    }
    LaunchedEffect(error, submission) {
        if (error != null) {
            shake.snapTo(0f)
            shake.animateTo(-7f, tween(45))
            shake.animateTo(6f, tween(65))
            shake.animateTo(-3f, tween(55))
            shake.animateTo(0f, tween(50))
        }
    }
    val keypadEnabled = !busy && !submittedFlash
    val filled = if (submittedFlash) length else pin.length
    val onDigit: (String) -> Unit = { digit ->
        if (!busy && !submittedFlash && pin.length < length) {
            if (pin.isEmpty()) {
                errorDismissed = true
                currentInputStarted()
            }
            val next = pin + digit
            if (next.length == length) {
                // 先清除敏感输入并交给业务，短暂圆点反馈只保留位数。
                pin = ""
                submittedFlash = true
                submission += 1
                currentSubmit(next)
            } else {
                pin = next
            }
        }
    }
    CalmBackground(Modifier.fillMaxSize()) {
        BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()) {
            val wide = maxWidth >= 540.dp && maxWidth > maxHeight
            val compact = maxHeight < 690.dp || LocalDensity.current.fontScale > 1.25f
            val header: @Composable () -> Unit = {
                Column(verticalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 12.dp)) {
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(if (alarm) Icons.Outlined.NotificationsActive else Icons.Outlined.Lock, null, Modifier.size(19.dp),
                            if (alarm) colors.error else colors.primary)
                        Text("专用 PIN", Modifier.weight(1f).padding(start = 8.dp), style = MaterialTheme.typography.titleMedium)
                        if (onCancel != null) IconButton(onClick = onCancel, enabled = !busy, modifier = Modifier.size(48.dp)) {
                            Icon(Icons.Outlined.Close, "取消", Modifier.size(22.dp))
                        }
                    }
                    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall,
                                fontWeight = FontWeight.SemiBold, color = if (alarm) colors.error else colors.onSurface)
                            Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                        }
                        if (mode == PinMode.CHALLENGE) CountdownRing(remainingMillis, totalDurationMillis, Modifier.size(74.dp))
                    }
                    if (!timerNote.isNullOrBlank()) Text(timerNote, style = MaterialTheme.typography.bodySmall,
                        color = if (alarm) colors.error else colors.onSurfaceVariant)
                }
            }
            val keyboard: @Composable () -> Unit = {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 10.dp)) {
                    Row(Modifier.graphicsLayer { translationX = shake.value.dp.toPx() }
                        .clearAndSetSemantics { contentDescription = "已输入 $filled 位 PIN，共 $length 位"; password() },
                        horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        repeat(length) { index -> PinDot(index < filled, dotColor, visibleError != null, busy) }
                    }
                    Text(visibleError ?: if (busy) "正在确认…" else "输完 $length 位自动确认",
                        Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodySmall,
                        color = if (visibleError != null) colors.error else colors.onSurfaceVariant, textAlign = TextAlign.Center)
                    if (!attemptsNote.isNullOrBlank()) Text(attemptsNote, style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant, textAlign = TextAlign.Center)
                    for (row in 0..2) {
                        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(9.dp)) {
                            for (column in 1..3) {
                                val digit = (row * 3 + column).toString()
                                PinKey(digit, false, keypadEnabled, { onDigit(digit) }, Modifier.weight(1f), compact)
                            }
                        }
                    }
                    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(9.dp)) {
                        Spacer(Modifier.weight(1f))
                        PinKey("0", false, keypadEnabled, { onDigit("0") }, Modifier.weight(1f), compact)
                        PinKey("", true, keypadEnabled && pin.isNotEmpty(), { pin = pin.dropLast(1) }, Modifier.weight(1f), compact)
                    }
                }
            }
            if (wide) {
                Row(Modifier.align(Alignment.Center).widthIn(max = 840.dp).fillMaxWidth()
                    .verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 10.dp),
                    Arrangement.spacedBy(28.dp), Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) { header() }
                    Column(Modifier.weight(1f)) { keyboard() }
                }
            } else {
                Column(Modifier.align(Alignment.TopCenter).widthIn(max = 440.dp).fillMaxWidth()
                    .verticalScroll(rememberScrollState()).heightIn(min = maxHeight)
                    .padding(horizontal = if (maxWidth < 360.dp) 16.dp else 24.dp, vertical = if (compact) 10.dp else 24.dp),
                    verticalArrangement = Arrangement.SpaceBetween) {
                    header()
                    Spacer(Modifier.height(if (compact) 14.dp else 32.dp))
                    keyboard()
                }
            }
        }
    }
}

/** 平滑绘制业务层给出的剩余时间；显示动画不拥有报警截止时间。 */
@Composable
private fun CountdownRing(remainingMillis: Long, totalDurationMillis: Long, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val duration = totalDurationMillis.coerceAtLeast(1L)
    val remaining = remainingMillis.coerceIn(0L, duration)
    val target = remaining.toFloat() / duration.toFloat()
    val fraction by animateFloatAsState(target, tween(100, easing = LinearEasing), label = "countdownRing")
    Box(modifier.clearAndSetSemantics {
        contentDescription = "剩余 ${ceil(remaining / 1000.0).toInt()} 秒"
        progressBarRangeInfo = ProgressBarRangeInfo(target, 0f..1f)
    }, contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val stroke = 4.dp.toPx()
            val inset = stroke / 2 + 4.dp.toPx()
            val diameter = size.minDimension - 2 * inset
            val topLeft = Offset((size.width - diameter) / 2, (size.height - diameter) / 2)
            val center = Offset(size.width / 2, size.height / 2)
            drawCircle(colors.surfaceContainerHighest, diameter / 2, center, style = Stroke(stroke))
            if (fraction > 0f) {
                drawArc(colors.primary, -90f, 360f * fraction, false, topLeft, Size(diameter, diameter), style = Stroke(stroke, cap = StrokeCap.Round))
                val angle = (-90f + 360f * fraction) * PI.toFloat() / 180f
                drawCircle(colors.onPrimaryContainer, stroke * 0.3f,
                    center + Offset(cos(angle), sin(angle)) * (diameter / 2))
            }
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(ceil(remaining / 1000.0).toInt().toString(), style = MaterialTheme.typography.titleLarge, color = colors.primary)
            Text("秒", style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
        }
    }
}

/** 用轻微弹性圆点表示输入位数，不保存或展示密码内容。 */
@Composable
private fun PinDot(filled: Boolean, tint: Color, error: Boolean, busy: Boolean) {
    val scale by animateFloatAsState(if (filled) 1.16f else 1f, spring(0.58f, 430f), label = "pinDot")
    Canvas(Modifier.size(16.dp).graphicsLayer { scaleX = scale; scaleY = scale; alpha = if (busy) 0.65f else 1f }) {
        // 颜色由四点共同拥有；填入只改变尺寸与实心状态，避免逐点颜色过渡不一致。
        if (filled) drawCircle(tint)
        else drawCircle(tint.copy(alpha = if (error) 0.8f else 0.46f), radius = size.minDimension / 2f - 1.dp.toPx(), style = Stroke(1.5.dp.toPx()))
    }
}

/** 数字键按压时缩放和变圆角，同时保留完整按键尺寸与无障碍语义。 */
@Composable
private fun PinKey(label: String, backspace: Boolean, enabled: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, compact: Boolean) {
    val colors = MaterialTheme.colorScheme
    LiquidGlass(
        onClick = onClick,
        enabled = enabled,
        radius = 16.dp,
        modifier = modifier.heightIn(min = if (compact) 48.dp else 60.dp)
            .semantics { role = Role.Button; if (backspace) contentDescription = "删除上一位" },
    ) {
        Box(Modifier.fillMaxWidth().padding(vertical = if (compact) 6.dp else 10.dp), contentAlignment = Alignment.Center) {
            if (backspace) {
                Icon(Icons.AutoMirrored.Outlined.Backspace, null, Modifier.size(25.dp), tint = colors.onSurfaceVariant.copy(alpha = if (enabled) 1f else 0.35f))
            } else {
                Text(label, style = MaterialTheme.typography.headlineLarge.copy(fontSize = 29.sp, lineHeight = 36.sp, fontWeight = FontWeight.Normal), textAlign = TextAlign.Center)
            }
        }
    }
}
