package cn.lockscreen.hurry.ui

import android.graphics.RuntimeShader
import android.util.Log
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** 静止的柔和蓝色氛围底，光照随触控变化，不在页面背后移动光带。 */
@Composable
internal fun CalmBackground(modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    val colors = MaterialTheme.colorScheme
    Box(modifier.background(colors.background).drawBehind {
        drawRect(Brush.radialGradient(
            listOf(colors.primaryContainer.copy(alpha = 0.44f), Color.Transparent),
            center = Offset(size.width * 0.45f, size.height * 0.19f),
            radius = size.width * 0.8f,
        ))
    }, content = content)
}

/** 折射仅绘制材质底层，文字与图标独立叠在上方，保证清晰度与可点击语义。 */
@Composable
internal fun LiquidGlass(
    modifier: Modifier = Modifier,
    radius: Dp = 26.dp,
    primary: Boolean = false,
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null,
    // 短暂保存只拦截重复操作；持续不可用时才降低透明度。
    dimmed: Boolean = !enabled,
    content: @Composable BoxScope.() -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val dark = colors.background.luminance() < 0.2f
    val interactions = remember { MutableInteractionSource() }
    val pressed by interactions.collectIsPressedAsState()
    var touch by remember { mutableStateOf(Offset(0.28f, 0.12f)) }
    val depth by animateFloatAsState(if (pressed && enabled) 1f else 0f, spring(0.54f, 430f), label = "glassDepth")
    val scaleX by animateFloatAsState(if (pressed && enabled) 0.95f else 1f, spring(0.53f, 390f), label = "glassWidth")
    val scaleY by animateFloatAsState(if (pressed && enabled) 0.92f else 1f, spring(0.53f, 390f), label = "glassHeight")
    val lightX by animateFloatAsState(if (pressed) touch.x else 0.28f, spring(0.72f, 130f), label = "glassLightX")
    val lightY by animateFloatAsState(if (pressed) touch.y else 0.12f, spring(0.72f, 130f), label = "glassLightY")
    val corner = radius * (1f - depth * 0.16f)
    val shape = RoundedCornerShape(corner)
    val shader = remember {
        try {
            RuntimeShader(LIQUID_GLASS_SHADER)
        } catch (failure: IllegalArgumentException) {
            // 极少数驱动不支持时保留可读的渐变材质，业务交互不依赖 GPU 特效。
            Log.w("LiquidGlass", "玻璃着色器不可用，使用渐变材质", failure)
            null
        }
    }
    val brush = remember(shader) { shader?.let(::ShaderBrush) }
    val container = if (primary) colors.primary else colors.surfaceContainer
    val foreground = if (primary) colors.onPrimary else colors.onSurface
    val clickable = if (onClick != null) Modifier
        .pointerInput(enabled) {
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    event.changes.firstOrNull { it.pressed }?.let { point ->
                        touch = Offset((point.position.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f),
                            (point.position.y / size.height.coerceAtLeast(1)).coerceIn(0f, 1f))
                    }
                }
            }
        }
        .clickable(interactionSource = interactions, indication = null, enabled = enabled, role = Role.Button, onClick = onClick)
    else Modifier
    Box(modifier.graphicsLayer { this.scaleX = scaleX; this.scaleY = scaleY; alpha = if (dimmed) 0.52f else 1f }
        .shadow(if (primary) 5.dp else 1.dp, shape, clip = false,
            ambientColor = colors.primary.copy(alpha = 0.12f), spotColor = Color.Black.copy(alpha = 0.12f))
        .clip(shape).then(clickable)) {
        Canvas(Modifier.matchParentSize()) {
            if (shader != null && brush != null) {
                shader.setFloatUniform("resolution", size.width, size.height)
                shader.setFloatUniform("radius", corner.toPx().coerceAtMost(size.minDimension / 2f))
                shader.setFloatUniform("density", density)
                shader.setFloatUniform("light", lightX, lightY)
                shader.setFloatUniform("press", depth)
                shader.setFloatUniform("dark", if (dark) 1f else 0f)
                shader.setFloatUniform("tinted", if (primary) 1f else 0f)
                shader.setColorUniform("base", container.toArgb())
                shader.setColorUniform("accent", colors.primaryContainer.toArgb())
                drawRect(brush)
            } else {
                // 主按钮降级仍保持同一实色对比，不把文字放在另一套前景色的浅/深容器上。
                if (primary) drawRect(container)
                else drawRect(Brush.linearGradient(listOf(container, colors.primaryContainer, container)))
            }
        }
        CompositionLocalProvider(LocalContentColor provides foreground) { content() }
    }
}

// 有限厚度圆角透镜：静止底纹在边缘按法线偏折，触控仅改变厚度、光线和高光。
// 不采样文字层，也没有横向漂移或循环扫描的光带。
private const val LIQUID_GLASS_SHADER = """
uniform float2 resolution;
uniform float radius;
uniform float density;
uniform float2 light;
uniform float press;
uniform float dark;
uniform float tinted;
layout(color) uniform half4 base;
layout(color) uniform half4 accent;

float roundedDistance(float2 p) {
    float2 q = abs(p - resolution * 0.5) - resolution * 0.5 + radius;
    return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - radius;
}

half3 substrate(float2 uv) {
    float glow = exp(-dot((uv-float2(.2,.12))*float2(1.1,.8), (uv-float2(.2,.12))*float2(1.1,.8))*2.0);
    float shading = clamp(.06 + .12 * uv.y - .035 * uv.x, 0.0, .22);
    half3 c = mix(base.rgb, accent.rgb, half(.17 * (1.0-tinted)));
    c = mix(c, half3(1.0), half(glow * mix(.16,.065,dark) * (1.0-.2*tinted)));
    return c * half(1.0-shading * mix(.34,.16,dark));
}

half4 main(float2 p) {
    float d = roundedDistance(p);
    float inside = -d;
    float eps = .7;
    float2 normal = normalize(float2(roundedDistance(p + float2(eps,0.0))-roundedDistance(p-float2(eps,0.0)),
        roundedDistance(p+float2(0.0,eps))-roundedDistance(p-float2(0.0,eps))) + float2(.00001));
    float width = min(10.0*density, min(resolution.x,resolution.y)*.21);
    float rim = 1.0-smoothstep(0.0,width,max(inside,0.0));
    float bevel = rim * rim;
    float2 refracted = p - normal * bevel * density * (9.0 + press*5.0);
    float2 uv = refracted / resolution;
    half3 col = substrate(uv);
    float2 direction = normalize(light-float2(.5,.5)+float2(.00001));
    float facing = dot(normal, direction);
    float highlight = pow(max(0.0,facing),3.0);
    float fineRim = exp(-abs(inside-1.1*density)/(1.05*density));
    float caustic = exp(-abs(inside-4.5*density)/(2.0*density));
    float shade = pow(max(0.0,-facing),2.0);
    col = mix(col, half3(.78,.89,1.0), half(bevel * .14 * (1.0-tinted)));
    col = mix(col, half3(1.0), half(clamp(fineRim*(.14 + .39*highlight) + caustic*highlight*.13, 0.0, .76)));
    col *= half(1.0 - bevel*shade*mix(.065,.15,dark));
    col += half3(.02,.035,.065) * half(caustic * max(0.0, normal.y) * (1.0-tinted));
    return half4(col, 1.0);
}
"""
