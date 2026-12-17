package cn.raincheck.android.ui.components

import android.os.Build
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import cn.raincheck.android.ui.theme.LiquidTheme
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
fun FloatingLiquidTabBar(
    items: List<LiquidTabItem>,
    selectedKey: String,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (items.isEmpty()) return
    val colors = LiquidTheme.colors
    val haptic = LocalHapticFeedback.current
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val selected = items.indexOfFirst { it.key == selectedKey }.coerceAtLeast(0)
    val interactions = remember { MutableInteractionSource() }
    val pressed by interactions.collectIsPressedAsState()
    val track = rememberLayerBackdrop()
    var dragging by remember(items) { mutableStateOf(false) }
    var position by remember(items) { mutableFloatStateOf(selected.toFloat()) }
    var velocity by remember(items) { mutableFloatStateOf(0f) }
    var release by remember(items) { mutableIntStateOf(0) }
    val active by rememberUpdatedState(selected)
    val select by rememberUpdatedState(onSelect)
    val preview by remember(items) {
        derivedStateOf { position.roundToInt().coerceIn(items.indices) }
    }

    // Pointer coordinates own the lens during drag. Only taps and releases use a spring.
    LaunchedEffect(selected, dragging, items, release) {
        if (dragging) return@LaunchedEffect
        val target = selected.toFloat()
        val distance = abs(target - position)
        val limit = minOf(4f, distance * 14f)
        animate(
            initialValue = position,
            targetValue = target,
            initialVelocity = velocity.coerceIn(-limit, limit),
            animationSpec = spring(dampingRatio = .80f, stiffness = 405f, visibilityThreshold = .001f),
        ) { value, speed ->
            if (!dragging) {
                position = value
                velocity = speed
            }
        }
    }
    val lift by animateFloatAsState(
        if (pressed || dragging) 1f else 0f, spring(.78f, 450f), label = "tabLift",
    )
    val travel = { if (dragging) 0f else abs(position - selected).coerceAtMost(1f) }
    val depth = { maxOf(lift, travel()).coerceIn(0f, 1f) }

    BoxWithConstraints(
        modifier.navigationBarsPadding()
            .padding(horizontal = 24.dp, vertical = 14.dp)
            .widthIn(max = 360.dp)
            .fillMaxWidth()
            .selectableGroup()
            .pointerInput(items, rtl) {
                val inset = 4.dp.toPx()
                val tracker = VelocityTracker()
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val slotPx = (size.width - 2f * inset).coerceAtLeast(1f) / items.size
                    val direction = if (rtl) -1f else 1f
                    fun logical(x: Float): Float {
                        val offset = if (rtl) size.width - x else x
                        return (offset - inset) / slotPx - .5f
                    }
                    val contact = logical(down.position.x)
                    val grab = if (abs(contact - position) <= .5f) contact - position else 0f
                    tracker.resetTracking()
                    tracker.addPosition(down.uptimeMillis, down.position)
                    val start = awaitHorizontalTouchSlopOrCancellation(down.id) { change, _ ->
                        change.consume()
                    } ?: return@awaitEachGesture

                    fun move(x: Float) {
                        val next = (logical(x) - grab).coerceIn(0f, items.lastIndex.toFloat())
                        if (next.roundToInt() != position.roundToInt()) {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        }
                        position = next
                    }
                    dragging = true
                    velocity = 0f
                    try {
                        tracker.addPosition(start.uptimeMillis, start.position)
                        move(start.position.x)
                        val released = horizontalDrag(start.id) { change ->
                            tracker.addPosition(change.uptimeMillis, change.position)
                            move(change.position.x)
                            change.consume()
                        }
                        if (released) {
                            // Include lift-off so a pause before release loses its earlier momentum.
                            currentEvent.changes.firstOrNull { it.id == start.id }?.let {
                                tracker.addPosition(it.uptimeMillis, it.position)
                            }
                            velocity = direction * tracker.calculateVelocity().x / slotPx
                            val destination = position.roundToInt().coerceIn(items.indices)
                            if (destination != active) select(items[destination].key)
                        }
                    } finally {
                        // A short drag may start and end between two frames on the same tab.
                        release++
                        dragging = false
                    }
                }
            },
        contentAlignment = Alignment.CenterStart,
    ) {
        val slot = (maxWidth - 8.dp) / items.size
        // Capture glyphs after the track blur. Only the thin rim of the moving lens
        // refracts them, with no second copy of the labels or their accessibility nodes.
        Box(
            Modifier.fillMaxWidth().height(64.dp)
                .then(if (Build.VERSION.SDK_INT >= 31) Modifier.layerBackdrop(track) else Modifier),
        ) {
            Box(Modifier.matchParentSize().glassControl(GlassControl.Dock, moving = depth))
            Row(Modifier.fillMaxSize().padding(4.dp)) {
                items.forEachIndexed { index, item ->
                    // Smoothly grow the original vector and type as the lens crosses this slot.
                    // Keep both baselines fixed and avoid scaling a rasterized text layer.
                    val proximity = (1f - abs(position - index) / .70f).coerceIn(0f, 1f)
                    val focus = proximity * proximity * (3f - 2f * proximity)
                    val zoom = focus * (.40f + .60f * depth())
                    val highlighted = index == if (dragging) preview else selected
                    val tint by animateColorAsState(
                        if (highlighted) colors.accent else colors.secondaryText, label = "tabTint",
                    )
                    Column(
                        Modifier.weight(1f).fillMaxHeight()
                            .selectable(
                                selected = index == selected,
                                interactionSource = interactions,
                                indication = null,
                                role = Role.Tab,
                                onClick = {
                                    if (index != selected) {
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        select(item.key)
                                    }
                                },
                            ),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(1.dp, Alignment.CenterVertically),
                    ) {
                        Box(Modifier.height(25.dp), contentAlignment = Alignment.Center) {
                            Icon(item.icon, null, tint = tint, modifier = Modifier.size((23f + 2f * zoom).dp))
                        }
                        val label = MaterialTheme.typography.labelSmall
                        Text(
                            item.label, style = label, color = tint,
                            fontSize = label.fontSize * (1f + .045f * zoom),
                            fontWeight = FontWeight.Medium, maxLines = 1,
                        )
                    }
                }
            }
        }
        // Resize the lens itself so the captured type stays on the original pixel grid.
        val lensWidth = slot * (1f + .045f * travel()) * (1f + .035f * depth())
        val lensHeight = 56.dp * (1f - .025f * travel()) * (1f + .085f * depth())
        Box(
            Modifier.offset {
                val center = 4.dp.toPx() + (position + .5f) * slot.toPx()
                IntOffset((center - lensWidth.toPx() / 2f).roundToInt(), 0)
            }
                .width(lensWidth).height(lensHeight)
                .glassControl(GlassControl.Selection, source = track, moving = depth),
        )
    }
}
