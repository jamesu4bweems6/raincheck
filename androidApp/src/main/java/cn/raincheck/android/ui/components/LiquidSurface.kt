package cn.raincheck.android.ui.components

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import cn.raincheck.android.ui.theme.LiquidTheme
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.BackdropEffectScope
import com.kyant.backdrop.backdrops.rememberCanvasBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.highlight.Highlight
import com.kyant.backdrop.shadow.Shadow

// Never sample a layer that contains the glass itself. Sheets live in a separate window
// and receive their own background, independent of the activity's screen coordinates.
internal val LocalGlassSource = staticCompositionLocalOf<Backdrop?> { null }

// Some renderers reject the lens shader even on API 33+. Keep the blur and
// allow entry into the app without retrying a failed shader on every frame.
private var lensSupported = true

internal fun BackdropEffectScope.lensIfSupported(height: Float, amount: Float, depthEffect: Boolean = false) {
    if (Build.VERSION.SDK_INT < 33 || !lensSupported) return
    try {
        lens(height, amount, depthEffect = depthEffect)
    } catch (_: IllegalArgumentException) {
        lensSupported = false
    }
}

@Composable
fun LiquidCanvas(
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    LiquidBackground(modifier.fillMaxSize(), content)
}

@Composable
private fun LiquidBackground(modifier: Modifier, content: @Composable BoxScope.() -> Unit) {
    val background = LiquidTheme.colors.canvasBackground
    val source = rememberCanvasBackdrop { drawRect(background) }
    Box(modifier.background(background)) {
        CompositionLocalProvider(LocalGlassSource provides source) { content() }
    }
}

@Composable
internal fun Modifier.liquidSurface(
    shape: CornerBasedShape,
    tint: Color = LiquidTheme.colors.glassCardSurface,
    source: Backdrop? = LocalGlassSource.current,
    floating: Boolean = false,
): Modifier {
    val dark = LiquidTheme.colors.isDark
    val gleam = Brush.verticalGradient(
        listOf(Color.White.copy(if (dark) .036f else .12f), Color.Transparent, Color.White.copy(.015f)),
    )
    if (source == null || Build.VERSION.SDK_INT < 31) {
        val fill = if (floating) tint.copy(alpha = .96f) else tint
        return clip(shape).background(fill).background(gleam)
            .border(.75.dp, Color.White.copy(if (dark) .10f else .58f), shape)
    }
    return drawBackdrop(
        backdrop = source,
        shape = { shape },
        effects = {
            // Only floating controls sample moving content. A flat canvas needs no blur pass.
            if (floating) {
                blur(12.dp.toPx())
                lensIfSupported(12.dp.toPx(), 20.dp.toPx(), depthEffect = true)
            }
        },
        // Keep the specular rim behind labels on moving overlays. Additive highlights
        // can wash out the glyphs on some Android GPU drivers.
        highlight = if (floating) null else {
            { Highlight(width = .6.dp, alpha = if (dark) .22f else .48f) }
        },
        shadow = {
            Shadow(
                radius = if (floating) 15.dp else 5.dp,
                color = Color.Black.copy(if (floating) .11f else .035f),
            )
        },
        onDrawSurface = {
            drawRect(tint)
            drawRect(gleam)
        },
    ).clip(shape).then(
        if (floating) {
            val rim = Brush.linearGradient(
                listOf(Color.White.copy(if (dark) .34f else .92f), Color.Transparent, Color.White.copy(.4f)),
            )
            Modifier.border(1.dp, rim, shape)
        } else Modifier,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LiquidSheet(
    onDismissRequest: () -> Unit,
    sheetState: SheetState,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = LiquidTheme.colors
    val shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        sheetState = sheetState,
        shape = shape,
        containerColor = Color.Transparent,
        contentColor = colors.primaryText,
        scrimColor = Color.Black.copy(.36f),
        dragHandle = null,
    ) {
        LiquidBackground(Modifier.fillMaxWidth().clip(shape)) {
            Column(Modifier.fillMaxWidth()) {
                BottomSheetDefaults.DragHandle(
                    modifier = Modifier.align(androidx.compose.ui.Alignment.CenterHorizontally),
                    color = colors.secondaryText.copy(.42f),
                )
                content()
            }
        }
    }
}
