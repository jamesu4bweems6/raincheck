package cn.raincheck.android.ui.components

import android.os.Build
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import cn.raincheck.android.ui.theme.LiquidTheme
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.highlight.Highlight
import com.kyant.backdrop.highlight.HighlightStyle
import com.kyant.backdrop.shadow.InnerShadow
import com.kyant.backdrop.shadow.Shadow
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.tanh

internal enum class GlassControl { Primary, Secondary, Dock, Selection, Camera }

// Keep the hit area stationary. The optical layer follows displacement from the initial
// contact, not the absolute position, so touching an edge never makes the button jump.
@Composable
internal fun Modifier.glassControl(
    kind: GlassControl,
    enabled: Boolean = true,
    source: Backdrop? = LocalGlassSource.current,
    moving: () -> Float = { 0f },
): Modifier {
    val dark = LiquidTheme.colors.isDark || kind == GlassControl.Camera
    val dock = kind == GlassControl.Dock
    val selection = kind == GlassControl.Selection
    val primary = kind == GlassControl.Primary
    val scope = rememberCoroutineScope()
    val press = remember { Animatable(0f) }
    var start by remember { mutableStateOf(Offset.Zero) }
    var point by remember { mutableStateOf(Offset.Zero) }
    val input = if (!enabled || selection || dock) Modifier else Modifier.pointerInput(Unit) {
        var animation: Job? = null
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            start = down.position
            point = start
            animation?.cancel()
            val rise = scope.launch { press.animateTo(1f, spring(.72f, 580f)) }
            try {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                    if (!change.pressed || change.position.y !in 0f..size.height.toFloat()) break
                    point = change.position
                    // Yield to a parent scroll without intercepting the button's click.
                    val final = awaitPointerEvent(PointerEventPass.Final)
                    if (final.changes.any { it.isConsumed && it.position != it.previousPosition }) break
                }
            } finally {
                animation = scope.launch {
                    // Give a short tap a visible response even if down/up share a frame.
                    if (press.value < .08f) {
                        withFrameNanos { }
                        withFrameNanos { }
                    }
                    rise.cancel()
                    press.animateTo(0f, spring(.58f, 385f))
                }
            }
        }
    }
    val progress = {
        (if (dock || selection) moving() else press.value).coerceIn(0f, 1f)
    }
    val transform: GraphicsLayerScope.() -> Unit = {
        val amount = if (dock || selection) progress() else press.value
        val height = size.height.coerceAtLeast(1f)
        val width = size.width.coerceAtLeast(1f)
        when {
            dock -> {
                scaleX = 1f + 4.dp.toPx() / width * amount
                scaleY = scaleX
            }
            selection -> Unit
            else -> {
                val delta = point - start
                val travel = 8.dp.toPx()
                translationX = travel * tanh(.055f * delta.x / travel) * amount
                translationY = travel * tanh(.055f * delta.y / travel) * amount
                val expansion = 3.dp.toPx() / height * amount
                scaleX = 1f + expansion * (1f + (abs(delta.x) / width).coerceAtMost(.8f))
                scaleY = 1f + expansion * (1f + (abs(delta.y) / width).coerceAtMost(.5f))
            }
        }
    }
    val surface = when {
        selection -> if (dark) Color.White.copy(.14f) else Color.Black.copy(.065f)
        kind == GlassControl.Camera -> Color.Black.copy(.62f)
        dock -> if (dark) Color(0x70121212) else Color(0x70FAFAFA)
        dark -> Color.White.copy(if (primary) .14f else .075f)
        else -> Color.White.copy(if (primary) .42f else .22f)
    }
    // A continuous, achromatic light field gives a lens something to bend on a
    // uniform page. Render it before refraction, never over the text or icons.
    val light = remember(dark) {
        Brush.verticalGradient(
            0f to Color.White.copy(if (dark) .20f else .9f),
            .38f to Color.Transparent,
            .84f to Color.Black.copy(if (dark) .09f else .055f),
            1f to Color.White.copy(if (dark) .10f else .55f),
        )
    }
    val material = if (source != null && Build.VERSION.SDK_INT >= 31) {
        Modifier.drawBackdrop(
            backdrop = source,
            shape = { CircleShape },
            effects = {
                if (!selection) blur(if (dock) 8.dp.toPx() else 2.dp.toPx())
                if (Build.VERSION.SDK_INT >= 33) {
                    when {
                        selection -> lens(5.dp.toPx() * progress(), .85.dp.toPx() * progress())
                        dock -> lens(16.dp.toPx(), 14.dp.toPx())
                        else -> lens(12.dp.toPx(), (24f + 4f * progress()).dp.toPx())
                    }
                }
            },
            layerBlock = if (selection) null else transform,
            highlight = {
                Highlight(
                    width = .8.dp,
                    alpha = if (selection) .28f else (if (dark) .42f else .78f) + progress() * .20f,
                    style = HighlightStyle.Plain(
                        color = Color.White.copy(if (dark) .50f else .82f),
                        blendMode = BlendMode.SrcOver,
                    ),
                )
            },
            shadow = {
                Shadow(
                    radius = if (dock) 18.dp else 9.dp,
                    offset = DpOffset(0.dp, if (selection) 1.dp else 3.dp),
                    color = Color.Black.copy(if (dock || primary) .13f else .08f),
                    alpha = if (selection) progress() else 1f,
                )
            },
            innerShadow = {
                InnerShadow(
                    radius = if (selection) 6.dp else 3.dp,
                    offset = DpOffset(0.dp, (-1).dp),
                    color = Color.Black.copy(if (dark) .20f else .09f),
                    alpha = if (selection) progress() else .65f,
                )
            },
            onDrawBackdrop = { drawSource ->
                drawSource()
                if (!selection && !dock) drawRect(light)
            },
            onDrawSurface = {
                drawRect(surface, alpha = if (selection) 1f - .36f * progress() else 1f)
            },
        )
    } else {
        Modifier.graphicsLayer(transform)
            .shadow(if (selection) 0.dp else 5.dp, CircleShape)
            .background(if (dock) surface.copy(.95f) else surface, CircleShape)
            .then(if (dock || selection) Modifier else Modifier.background(light, CircleShape))
    }
    return this.then(input).then(material).clip(CircleShape)
        .border(.65.dp, Color.White.copy(if (dark) .17f else if (selection) .32f else .82f), CircleShape)
        .drawBehind {
            val amount = progress()
            if (amount > 0f && !selection && !dock) {
                // The reflection only exists while touching. Keep it underneath the label.
                val center = Offset(point.x.coerceIn(0f, size.width), point.y.coerceIn(0f, size.height))
                val reflection = Brush.radialGradient(
                    listOf(Color.White.copy(if (dark) .16f else .36f), Color.Transparent),
                    center = center, radius = size.minDimension.coerceAtLeast(1f) * 1.5f,
                )
                drawRect(reflection, alpha = amount)
            }
        }
}
