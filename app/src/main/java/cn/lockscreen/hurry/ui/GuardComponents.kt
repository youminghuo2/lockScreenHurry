package cn.lockscreen.hurry.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material3.Surface
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlin.coroutines.coroutineContext
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/** 绘制保持足够触控面积的弹性胶囊主操作。 */
@Composable
internal fun GuardActionButton(
    text: String,
    icon: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    secondary: Boolean = false,
    enabled: Boolean = true,
) {
    val interactions = remember { MutableInteractionSource() }
    val pressed by interactions.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) .98f else 1f, spring(.7f, 450f), label = "guardActionPress")
    Surface(onClick = onClick, enabled = enabled, interactionSource = interactions,
        modifier = modifier.fillMaxWidth().graphicsLayer { scaleX = scale; scaleY = scale },
        shape = RoundedCornerShape(18.dp), color = if (secondary) Color(0xFF32496A) else Color(0xFFECF4FF),
        contentColor = if (secondary) Color.White else Color(0xFF1B355C)) {
        Row(Modifier.heightIn(min = 52.dp).padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, Modifier.size(20.dp))
            Text(text, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
            Icon(Icons.AutoMirrored.Outlined.ArrowForward, null, Modifier.size(19.dp))
        }
    }
}

/** 以同一个柔和轮廓衔接月亮与盾牌，只在守护状态切换时运动。 */
// 当前增加可见页面的呼吸与星点循环；关闭系统动画或页面 STOP 时停止逐帧更新。
@Composable
internal fun GuardHeroArt(active: Boolean, modifier: Modifier = Modifier, confirmed: Boolean = false, motionEnabled: Boolean = true) {
    val transition = animateFloatAsState(if (active) 1f else 0f, spring(0.7f, 110f), label = "moonToShield")
    val confirmation = animateFloatAsState(if (confirmed) 1f else 0f, spring(0.62f, 120f), label = "confirmedCheck")
    val elapsed = rememberHeroMotionTime(motionEnabled)
    val contour = remember { Path() }
    val moonPath = remember { Path() }
    val shieldPath = remember { Path() }
    val checkPath = remember { Path() }
    val sparklePath = remember { Path() }
    val colors = MaterialTheme.colorScheme.copy(
        primary = Color(0xFFDFECFF), primaryContainer = Color(0xFF6383B2),
        onPrimary = Color(0xFF16355E), surfaceContainerLowest = Color(0xFF385981), tertiary = Color(0xFFB6DAE9),
    )
    Canvas(modifier = modifier) {
        // 所有逐帧状态在绘制阶段读取，避免带动首页文字、按钮和布局重组。
        val fraction = transition.value
        val p = fraction.coerceIn(0f, 1f)
        val q = confirmation.value.coerceIn(0f, 1f)
        val seconds = elapsed.value
        val tau = 2f * PI.toFloat()
        val breathe = sin(seconds * tau / 6f)
        val drift = sin(seconds * tau / 8f)
        val unit = size.minDimension
        val baseCenter = Offset(size.width / 2, size.height / 2)
        val center = baseCenter + Offset(unit * 0.009f * sin(seconds * tau / 12f), -unit * 0.021f * drift)
        val radius = unit * 0.33f * (1f + 0.035f * breathe)
        // 已确认的静谧稿取消环绕线；两层柔软轮廓和卫星图案独立轻浮动。
        rotate(18f + 8f * drift, center) {
            drawRoundRect(Brush.linearGradient(listOf(colors.primaryContainer.copy(alpha = 0.65f), colors.primary.copy(alpha = 0.16f))),
                center - Offset(unit * .35f, unit * .35f), Size(unit * .7f, unit * .7f), CornerRadius(unit * .22f))
        }
        rotate(-15f + fraction * 10f + 5f * drift, center) {
            val blob = contour.apply { reset() }
            repeat(181) { index ->
                val angle = index / 180f * 2f * PI.toFloat()
                val bump = 1f + (0.105f - p * 0.025f + 0.02f * breathe) * cos(4f * angle)
                val point = center + Offset(cos(angle), sin(angle)) * radius * bump
                if (index == 0) blob.moveTo(point.x, point.y) else blob.lineTo(point.x, point.y)
            }
            blob.close()
            drawPath(blob, Brush.linearGradient(listOf(colors.primaryContainer, colors.primary.copy(alpha = .45f), colors.primaryContainer),
                start = center - Offset(radius, radius), end = center + Offset(radius, radius)))
            drawPath(blob, Brush.linearGradient(listOf(Color.White.copy(alpha = .78f), Color.White.copy(alpha = .08f), colors.primary.copy(alpha = .65f)),
                start = center - Offset(radius, radius), end = center + Offset(radius, radius)), style = Stroke(1.4.dp.toPx()))
            drawPath(blob, Brush.radialGradient(listOf(Color.White.copy(alpha = .18f + .04f * breathe), Color.Transparent),
                center - Offset(radius * .45f, radius * .55f), radius * 1.4f))
        }
        scale((1f - p * 0.16f) * (1f + 0.025f * breathe), pivot = center) {
            val moon = moonPath.apply {
                reset()
                moveTo(center.x + unit * 0.1f, center.y - unit * 0.205f)
                cubicTo(center.x - unit * 0.185f, center.y - unit * 0.275f, center.x - unit * 0.28f, center.y + unit * 0.125f, center.x - unit * 0.045f, center.y + unit * 0.205f)
                cubicTo(center.x + unit * 0.115f, center.y + unit * 0.26f, center.x + unit * 0.235f, center.y + unit * 0.14f, center.x + unit * 0.23f, center.y + unit * 0.02f)
                cubicTo(center.x + unit * 0.025f, center.y + unit * 0.09f, center.x - unit * 0.03f, center.y - unit * 0.09f, center.x + unit * 0.1f, center.y - unit * 0.205f)
                close()
            }
            rotate(5f * drift, center) { drawPath(moon, colors.primary.copy(alpha = 1f - p)) }
        }
        scale((0.75f + p * 0.25f) * (1f + 0.025f * breathe), pivot = center) {
            val shield = shieldPath.apply {
                reset()
                moveTo(center.x, center.y - unit * 0.23f)
                quadraticTo(center.x + unit * 0.1f, center.y - unit * 0.165f, center.x + unit * 0.19f, center.y - unit * 0.15f)
                lineTo(center.x + unit * 0.18f, center.y + unit * 0.02f)
                cubicTo(center.x + unit * 0.17f, center.y + unit * 0.14f, center.x + unit * 0.07f, center.y + unit * 0.21f, center.x, center.y + unit * 0.25f)
                cubicTo(center.x - unit * 0.07f, center.y + unit * 0.21f, center.x - unit * 0.17f, center.y + unit * 0.14f, center.x - unit * 0.18f, center.y + unit * 0.02f)
                lineTo(center.x - unit * 0.19f, center.y - unit * 0.15f)
                quadraticTo(center.x - unit * 0.1f, center.y - unit * 0.165f, center.x, center.y - unit * 0.23f)
                close()
            }
            drawPath(shield, colors.primary.copy(alpha = p), style = Stroke(3.2.dp.toPx(), cap = StrokeCap.Round))
            val check = checkPath.apply {
                reset()
                moveTo(center.x - unit * 0.075f, center.y)
                lineTo(center.x - unit * 0.015f, center.y + unit * 0.06f)
                lineTo(center.x + unit * 0.09f, center.y - unit * 0.06f)
            }
            drawPath(check, colors.primary.copy(alpha = p), style = Stroke(3.5.dp.toPx(), cap = StrokeCap.Round))
        }
        if (q > 0f) {
            // 确认勾号分两段描出，循环只做轻呼吸，不重复扮演业务确认事件。
            val badgeCenter = center + Offset(unit * .24f, unit * .2f)
            drawCircle(colors.primary, unit * .095f * q, badgeCenter)
            scale((0.9f + 0.1f * confirmation.value) * (1f + 0.03f * breathe), pivot = badgeCenter) {
                val start = badgeCenter + Offset(-unit * 0.045f, -unit * 0.002f)
                val elbow = badgeCenter + Offset(-unit * 0.01f, unit * 0.03f)
                val end = badgeCenter + Offset(unit * 0.048f, -unit * 0.034f)
                val first = (q / 0.42f).coerceIn(0f, 1f)
                val second = ((q - 0.42f) / 0.58f).coerceIn(0f, 1f)
                drawLine(colors.onPrimary.copy(alpha = q), start, start + (elbow - start) * first,
                    strokeWidth = 2.5.dp.toPx(), cap = StrokeCap.Round)
                if (second > 0f) drawLine(colors.onPrimary.copy(alpha = q), elbow, elbow + (end - elbow) * second,
                    strokeWidth = 2.5.dp.toPx(), cap = StrokeCap.Round)
            }
        }
        val starAngle = -2.28f
        val sparkleCenter = baseCenter + Offset(cos(starAngle), sin(starAngle)) * unit * 0.45f
        val sparkle = sparklePath.apply {
            reset()
            moveTo(sparkleCenter.x, sparkleCenter.y - unit * 0.055f)
            quadraticTo(sparkleCenter.x + unit * 0.012f, sparkleCenter.y - unit * 0.012f, sparkleCenter.x + unit * 0.055f, sparkleCenter.y)
            quadraticTo(sparkleCenter.x + unit * 0.012f, sparkleCenter.y + unit * 0.012f, sparkleCenter.x, sparkleCenter.y + unit * 0.055f)
            quadraticTo(sparkleCenter.x - unit * 0.012f, sparkleCenter.y + unit * 0.012f, sparkleCenter.x - unit * 0.055f, sparkleCenter.y)
            quadraticTo(sparkleCenter.x - unit * 0.012f, sparkleCenter.y - unit * 0.012f, sparkleCenter.x, sparkleCenter.y - unit * 0.055f)
            close()
        }
        val twinkle = 0.86f + 0.2f * sin(seconds * tau / 4f)
        scale(twinkle, pivot = sparkleCenter) {
            rotate(12f * sin(seconds * tau / 8f), sparkleCenter) {
                drawPath(sparkle, colors.tertiary.copy(alpha = 0.8f + 0.2f * twinkle.coerceAtMost(1f)))
            }
        }
        // 两枚小玻璃图块保留图形层次，不再围着主图旋转。
        repeat(2) { satellite ->
            val tile = unit * if (satellite == 0) .215f else .19f
            val tileCenter = baseCenter + if (satellite == 0) Offset(unit * .39f, -unit * (.32f + .022f * drift))
                else Offset(-unit * .38f, unit * (.32f + .026f * breathe))
            rotate(if (satellite == 0) 8f * drift else -8f + 7f * breathe, tileCenter) {
                val top = tileCenter - Offset(tile / 2, tile / 2)
                drawRoundRect(Brush.linearGradient(listOf(colors.surfaceContainerLowest, colors.primaryContainer.copy(alpha = .86f))),
                    top, Size(tile, tile), CornerRadius(tile * .34f))
                drawRoundRect(Brush.linearGradient(listOf(Color.White.copy(alpha = .65f), colors.primary.copy(alpha = .4f))),
                    top, Size(tile, tile), CornerRadius(tile * .34f), style = Stroke(1.dp.toPx()))
                if (satellite == 0) {
                    val r = tile * .19f
                    val mini = Path().apply {
                        moveTo(tileCenter.x, tileCenter.y-r*1.3f)
                        lineTo(tileCenter.x+r, tileCenter.y-r*.7f)
                        cubicTo(tileCenter.x+r, tileCenter.y+r*.6f, tileCenter.x+r*.6f, tileCenter.y+r, tileCenter.x, tileCenter.y+r*1.3f)
                        cubicTo(tileCenter.x-r*.6f, tileCenter.y+r, tileCenter.x-r, tileCenter.y+r*.6f, tileCenter.x-r, tileCenter.y-r*.7f)
                        close()
                    }
                    drawPath(mini, colors.primary, style = Stroke(1.7.dp.toPx(), cap = StrokeCap.Round))
                } else {
                    drawLine(colors.primary, tileCenter - Offset(tile*.2f,0f), tileCenter + Offset(tile*.2f,0f), 1.8.dp.toPx(), StrokeCap.Round)
                    drawLine(colors.primary, tileCenter - Offset(0f,tile*.2f), tileCenter + Offset(0f,tile*.2f), 1.8.dp.toPx(), StrokeCap.Round)
                }
            }
        }
        drawCircle(Color(0xFF55B7C1), (4f + 0.5f * breathe).dp.toPx(),
            baseCenter + Offset(unit * .39f, unit * .37f))
        drawCircle(colors.primary.copy(alpha = 0.35f + 0.1f * breathe), 2.8.dp.toPx(),
            baseCenter + Offset(-unit * .38f, -unit * .05f))
    }
}

/** 仅在页面可见且系统允许动画时推进视觉时钟，后台恢复沿用当前相位。 */
@Composable
private fun rememberHeroMotionTime(enabled: Boolean): State<Float> {
    val elapsed = remember { Animatable(0f) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle, enabled) {
        if (!enabled) return@LaunchedEffect
        val durationScale = coroutineContext[MotionDurationScale]
        // 先读取一次，让平台初始化自己的系统设置观察；snapshotFlow 只负责观察状态。
        val initialScale = durationScale?.scaleFactor ?: 1f
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            snapshotFlow { durationScale?.scaleFactor ?: initialScale }.collectLatest { scale ->
                if (scale <= 0f) {
                    elapsed.snapTo(0f)
                } else {
                    while (isActive) {
                        elapsed.animateTo(24f, tween(((24f - elapsed.value) * 1_000).roundToInt().coerceAtLeast(1), easing = LinearEasing))
                        elapsed.snapTo(0f)
                    }
                }
            }
        }
    }
    return elapsed.asState()
}
