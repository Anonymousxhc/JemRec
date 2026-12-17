package com.jemcik.jemrec.ui.theme

import android.content.Context
import android.graphics.RuntimeShader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import com.jemcik.jemrec.Prefs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The liquid glass look: panels of refracting glass over a slow colour field.
 *
 * Off by default, its own preference, like a look (Looks). The field is a
 * function of position and time (AGSL), not a bitmap: the backdrop draws it
 * straight and a glass panel samples the same function bent along its lens,
 * so the curves show the field behind the panel moving as the panel moves,
 * with a chromatic split along the bend, a frost, a top-left sheen and a rim.
 *
 * AGSL's RuntimeShader is Android 13 (API 33); [SUPPORTED] keeps the look off
 * on 12 and under, where the plain grounds draw as usual.
 */
object LiquidGlass {
    private const val KEY = "liquid_glass"

    /** The look draws only where RuntimeShader exists (Android 13 and up). */
    val SUPPORTED get() = android.os.Build.VERSION.SDK_INT >= 33

    @Volatile private var flow: MutableStateFlow<Boolean>? = null

    private fun state(context: Context): MutableStateFlow<Boolean> =
        flow ?: synchronized(this) {
            flow ?: MutableStateFlow(
                runCatching { Prefs.of(context).getBoolean(KEY, false) }.getOrDefault(false)
            ).also { flow = it }
        }

    fun enabled(context: Context): Boolean = state(context).value

    fun changes(context: Context): StateFlow<Boolean> = state(context).asStateFlow()

    fun set(context: Context, on: Boolean) {
        runCatching { Prefs.of(context).edit { putBoolean(KEY, on) } }
        state(context).value = on
    }
}

/** Whether glass is on, as the screens read it; recomposes when it changes. */
@Composable
fun rememberLiquidGlass(): Boolean {
    val context = LocalContext.current
    return remember(context) { LiquidGlass.changes(context) }.collectAsState().value
}

/** The colour field, shared by the backdrop and every glass panel. */
private const val FIELD_AGSL = """
uniform float2 uSize;
uniform float uTime;
uniform float3 uBase;
uniform float3 uC1;
uniform float3 uC2;
uniform float3 uC3;

float blob(float2 p, float2 c, float r) {
    float2 d = (p - c) / r;
    return exp(-dot(d, d));
}

float3 liquid(float2 uv, float t) {
    float aspect = uSize.x / max(uSize.y, 1.0);
    float2 p = float2(uv.x * aspect, uv.y);
    float3 col = uBase;
    float2 c1 = float2(aspect * (0.20 + 0.13 * sin(t * 0.31)), 0.18 + 0.11 * cos(t * 0.23));
    float2 c2 = float2(aspect * (0.82 + 0.12 * cos(t * 0.27)), 0.32 + 0.13 * sin(t * 0.19));
    float2 c3 = float2(aspect * (0.46 + 0.16 * sin(t * 0.21 + 1.7)), 0.82 + 0.10 * cos(t * 0.29 + 0.6));
    float w1 = blob(p, c1, 0.62);
    float w2 = blob(p, c2, 0.55);
    float w3 = blob(p, c3, 0.70);
    col = mix(col, uC1, clamp(w1 * 0.72, 0.0, 1.0));
    col = mix(col, uC2, clamp(w2 * 0.60, 0.0, 1.0));
    col = mix(col, uC3, clamp(w3 * 0.52, 0.0, 1.0));
    return col;
}

half4 main(float2 fragCoord) {
    float2 uv = fragCoord / max(uSize, float2(1.0, 1.0));
    float3 col = liquid(uv, uTime);
    float2 v = uv - 0.5;
    col *= 1.0 - 0.30 * dot(v, v);
    return half4(half3(col), 1.0);
}
"""

/** One glass panel: a rounded rect whose lens bends the field at its edges. */
private const val GLASS_AGSL = """
uniform float2 uSize;
uniform float2 uOrigin;
uniform float2 uScreen;
uniform float uTime;
uniform float uRadius;
uniform float uDensity;
uniform float uTint;
uniform float3 uBase;
uniform float3 uC1;
uniform float3 uC2;
uniform float3 uC3;
uniform float3 uSurface;

float blob(float2 p, float2 c, float r) {
    float2 d = (p - c) / r;
    return exp(-dot(d, d));
}

float3 liquid(float2 uv, float t) {
    float aspect = uSize.x / max(uSize.y, 1.0);
    float2 p = float2(uv.x * aspect, uv.y);
    float3 col = uBase;
    float2 c1 = float2(aspect * (0.20 + 0.13 * sin(t * 0.31)), 0.18 + 0.11 * cos(t * 0.23));
    float2 c2 = float2(aspect * (0.82 + 0.12 * cos(t * 0.27)), 0.32 + 0.13 * sin(t * 0.19));
    float2 c3 = float2(aspect * (0.46 + 0.16 * sin(t * 0.21 + 1.7)), 0.82 + 0.10 * cos(t * 0.29 + 0.6));
    float w1 = blob(p, c1, 0.62);
    float w2 = blob(p, c2, 0.55);
    float w3 = blob(p, c3, 0.70);
    col = mix(col, uC1, clamp(w1 * 0.72, 0.0, 1.0));
    col = mix(col, uC2, clamp(w2 * 0.60, 0.0, 1.0));
    col = mix(col, uC3, clamp(w3 * 0.52, 0.0, 1.0));
    return col;
}

float3 fieldAt(float2 screenPx, float t) {
    float2 uv = screenPx / max(uScreen, float2(1.0, 1.0));
    return liquid(uv, t);
}

half4 main(float2 fragCoord) {
    float2 halfSize = uSize * 0.5;
    float2 p = fragCoord - halfSize;
    float r = min(uRadius, min(halfSize.x, halfSize.y));
    float2 q = abs(p) - (halfSize - float2(r, r));
    float sd = length(max(q, float2(0.0, 0.0))) + min(max(q.x, q.y), 0.0) - r;
    float mask = 1.0 - smoothstep(-1.0, 1.0, sd);
    if (mask <= 0.0) return half4(0.0, 0.0, 0.0, 0.0);

    float edge = max(-sd, 0.0);
    float band = max(r, 18.0 * uDensity);
    float lens = 1.0 - smoothstep(0.0, band, edge);
    lens = lens * lens;
    float2 n = normalize(p / max(halfSize, float2(1.0, 1.0)) + float2(0.0001, 0.0001));
    float2 bend = n * lens * 22.0 * uDensity;
    float2 base = uOrigin + fragCoord;

    float3 col = fieldAt(base + bend, uTime);
    float3 frost = fieldAt(base + bend + float2(4.0, 0.0) * uDensity, uTime)
                 + fieldAt(base + bend - float2(4.0, 0.0) * uDensity, uTime)
                 + fieldAt(base + bend + float2(0.0, 4.0) * uDensity, uTime)
                 + fieldAt(base + bend - float2(0.0, 4.0) * uDensity, uTime);
    frost *= 0.25;
    col = mix(col, frost, 0.35);

    float2 split = n * lens * 3.5 * uDensity;
    float3 chroma = float3(
        fieldAt(base + bend + split, uTime).r,
        col.g,
        fieldAt(base + bend - split, uTime).b);
    col = mix(col, chroma, 0.85);

    col = mix(col, uSurface, uTint);

    float2 uv = fragCoord / max(uSize, float2(1.0, 1.0));
    float sheen = smoothstep(0.65, 0.0, uv.x + uv.y * 0.6) * 0.10
                + smoothstep(0.25, 1.0, 1.0 - uv.y) * 0.04;
    col += float3(sheen, sheen, sheen);

    float rim = smoothstep(2.2 * uDensity, 0.0, edge) * 0.45;
    col += float3(rim, rim, rim);
    col *= 1.0 - 0.18 * smoothstep(1.0, 0.0, edge) * smoothstep(0.0, 1.0, edge);

    return half4(half3(clamp(col, 0.0, 1.0)), mask);
}
"""

/** Seconds since first draw, read in the draw phase so only drawing redraws. */
@Composable
private fun rememberFieldTime(): MutableFloatState {
    val time = remember { mutableFloatStateOf(0f) }
    LaunchedEffect(Unit) {
        val start = withFrameNanos { it }
        while (true) {
            withFrameNanos { now -> time.floatValue = (now - start) / 1_000_000_000f }
        }
    }
    return time
}

@RequiresApi(33)
private fun RuntimeShader.colour(name: String, color: Color) {
    setFloatUniform(name, floatArrayOf(color.red, color.green, color.blue))
}

/** The drifting colour field behind everything, filling its box. */
@RequiresApi(33)
@Composable
fun LiquidBackdrop(modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val time = rememberFieldTime()
    val shader = remember { RuntimeShader(FIELD_AGSL) }
    Box(
        modifier = modifier.drawWithCache {
            val brush = ShaderBrush(shader)
            onDrawBehind {
                shader.setFloatUniform("uSize", size.width, size.height)
                shader.setFloatUniform("uTime", time.floatValue)
                shader.colour("uBase", scheme.surface)
                shader.colour("uC1", scheme.primary)
                shader.colour("uC2", scheme.tertiary)
                shader.colour("uC3", scheme.secondary)
                drawRect(brush)
            }
        }
    )
}

/**
 * A rounded panel of refracting glass. Draws the bent field behind [content];
 * the content is drawn as usual on top, so text and controls stay readable.
 */
@RequiresApi(33)
@Composable
fun GlassPanel(
    modifier: Modifier = Modifier,
    radius: Dp = 20.dp,
    content: @Composable BoxScope.() -> Unit = {},
) {
    val scheme = MaterialTheme.colorScheme
    val dark = LocalDark.current
    val time = rememberFieldTime()
    val density = LocalDensity.current
    val root = LocalWindowInfo.current.containerSize
    var origin by remember { mutableStateOf(Offset.Zero) }
    val shader = remember { RuntimeShader(GLASS_AGSL) }
    Box(
        modifier = modifier
            .onGloballyPositioned { origin = it.positionInRoot() }
            .drawWithCache {
                val brush = ShaderBrush(shader)
                onDrawBehind {
                    shader.setFloatUniform("uSize", size.width, size.height)
                    shader.setFloatUniform("uOrigin", origin.x, origin.y)
                    shader.setFloatUniform("uScreen", root.width.toFloat().coerceAtLeast(1f), root.height.toFloat().coerceAtLeast(1f))
                    shader.setFloatUniform("uTime", time.floatValue)
                    shader.setFloatUniform("uRadius", radius.toPx())
                    shader.setFloatUniform("uDensity", density.density)
                    shader.setFloatUniform("uTint", if (dark) 0.46f else 0.58f)
                    shader.colour("uBase", scheme.surface)
                    shader.colour("uC1", scheme.primary)
                    shader.colour("uC2", scheme.tertiary)
                    shader.colour("uC3", scheme.secondary)
                    shader.colour("uSurface", scheme.surface)
                    drawRect(brush)
                }
            },
        content = content,
    )
}
