package cn.raincheck.android.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cn.raincheck.android.ui.theme.LiquidMetrics
import cn.raincheck.android.ui.theme.LiquidTheme
import cn.raincheck.android.ui.theme.monospaced
import cn.raincheck.android.ui.theme.tabular

@Composable
fun LiquidGlassCard(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = LiquidMetrics.cornerRadiusCard,
    contentPadding: PaddingValues = PaddingValues(LiquidMetrics.cardPadding),
    borderColor: Color = LiquidTheme.colors.hairline,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(cornerRadius)
    Column(
        modifier = modifier
            .liquidSurface(shape)
            .border(width = LiquidMetrics.hairlineWidth, color = borderColor, shape = shape)
            .then(
                if (onClick != null) {
                    Modifier.clickable(onClick = onClick)
                } else {
                    Modifier
                },
            )
            .padding(contentPadding),
        content = content,
    )
}

/**
 * Glass container for grouped lists, results and history entries.
 */
@Composable
fun LiquidElevatedCard(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = LiquidMetrics.cornerRadiusCard,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    borderColor: Color = LiquidTheme.colors.hairline,
    borderWidth: Dp = 1.dp,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(cornerRadius)

    Column(
        modifier = modifier
            .liquidSurface(shape)
            .border(width = borderWidth, color = borderColor, shape = shape)
            .then(
                if (onClick != null) {
                    Modifier.clickable(onClick = onClick)
                } else {
                    Modifier
                },
            )
            .padding(contentPadding),
        content = content,
    )
}

/**
 * Primary action with a pressed spring and loading state.
 */
@Composable
fun LiquidPrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    loading: Boolean = false,
    fullWidth: Boolean = false,
    minWidth: Dp = LiquidMetrics.buttonMinWidth,
    horizontalPadding: Dp = LiquidMetrics.buttonHorizontalPadding,
) {
    LiquidActionButton(
        text, onClick, modifier, icon, enabled, loading, fullWidth, minWidth, horizontalPadding,
        kind = GlassControl.Primary,
    )
}

/**
 * Secondary frosted glass button.
 * Pass `darkChrome = true` on full-screen camera overlays.
 */
@Composable
fun LiquidSecondaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    loading: Boolean = false,
    fullWidth: Boolean = false,
    minWidth: Dp = LiquidMetrics.buttonMinWidth,
    horizontalPadding: Dp = LiquidMetrics.buttonHorizontalPadding,
    darkChrome: Boolean = false,
) {
    LiquidActionButton(
        text, onClick, modifier, icon, enabled, loading, fullWidth, minWidth, horizontalPadding,
        kind = if (darkChrome) GlassControl.Camera else GlassControl.Secondary,
    )
}

@Composable
private fun LiquidActionButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier,
    icon: ImageVector?,
    enabled: Boolean,
    loading: Boolean,
    fullWidth: Boolean,
    minWidth: Dp,
    horizontalPadding: Dp,
    kind: GlassControl,
) {
    val colors = LiquidTheme.colors
    val effectiveEnabled = enabled && !loading
    val interactionSource = remember { MutableInteractionSource() }
    val alpha by animateFloatAsState(
        targetValue = if (enabled || loading) 1f else .5f,
        animationSpec = tween(160), label = "buttonOpacity",
    )
    val contentColor = when (kind) {
        GlassControl.Camera -> Color.White
        GlassControl.Primary -> colors.accent
        else -> colors.primaryText
    }
    Box(
        modifier = modifier
            .then(if (fullWidth) Modifier.fillMaxWidth() else Modifier.widthIn(min = minWidth))
            .defaultMinSize(minHeight = LiquidMetrics.buttonMinHeight)
            .alpha(alpha)
            .glassControl(kind, enabled = effectiveEnabled)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                enabled = effectiveEnabled,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(
                horizontal = horizontalPadding,
                vertical = LiquidMetrics.buttonVerticalPadding,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            if (loading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    strokeWidth = 2.dp,
                    color = contentColor,
                )
                Spacer(modifier = Modifier.width(8.dp))
            } else if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = contentColor,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(7.dp))
            }
            Text(
                text = text,
                style = MaterialTheme.typography.labelLarge.tabular(),
                fontWeight = if (kind == GlassControl.Primary) FontWeight.Bold else FontWeight.Medium,
                color = contentColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Compact action or tag capsule used for inline actions (全选, 粘贴, 复制诊断, 导出 JSON, 删除, 取消).
 */
@Composable
fun LiquidCapsulePill(
    text: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    foregroundColor: Color = LiquidTheme.colors.primaryText,
    fillColor: Color = LiquidTheme.colors.subtleSurface,
    borderColor: Color = LiquidTheme.colors.hairline,
    borderWidth: Dp = LiquidMetrics.hairlineWidth,
    minWidth: Dp = Dp.Unspecified,
    minHeight: Dp = 32.dp,
    horizontalPadding: Dp = 12.dp,
    verticalPadding: Dp = 6.dp,
    enabled: Boolean = true,
    tabular: Boolean = true,
    onClick: (() -> Unit)? = null,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val clickableEnabled = onClick != null && enabled

    val scale by animateFloatAsState(
        targetValue = if (pressed && clickableEnabled) 0.93f else 1f,
        animationSpec = spring(.52f, 640f),
        label = "capsuleScale",
    )
    val alpha by animateFloatAsState(
        targetValue = when {
            onClick != null && !enabled -> 0.45f
            pressed && clickableEnabled -> 0.78f
            else -> 1f
        },
        animationSpec = tween(durationMillis = 140),
        label = "capsuleAlpha",
    )

    val textStyle = MaterialTheme.typography.labelMedium.copy(
        fontWeight = FontWeight.SemiBold,
    ).let { if (tabular) it.tabular() else it }

    Box(
        modifier = modifier
            .then(
                if (minWidth != Dp.Unspecified) {
                    Modifier.defaultMinSize(minWidth = minWidth, minHeight = minHeight)
                } else {
                    Modifier.defaultMinSize(minHeight = minHeight)
                },
            )
            .scale(scale)
            .alpha(alpha)
            .clip(CircleShape)
            .background(fillColor)
            .border(width = borderWidth, color = borderColor, shape = CircleShape)
            .then(
                if (onClick != null) {
                    Modifier.clickable(
                        interactionSource = interactionSource,
                        indication = null,
                        enabled = enabled,
                        role = Role.Button,
                        onClick = onClick,
                    )
                } else {
                    Modifier
                },
            )
            .padding(horizontal = horizontalPadding, vertical = verticalPadding),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = foregroundColor,
                    modifier = Modifier.size(14.dp),
                )
            }
            Text(
                text = text,
                style = textStyle,
                color = foregroundColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Status chip with optional semantic tint.
 */
@Composable
fun LiquidStatusChip(
    text: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    emphasized: Boolean = false,
) {
    val colors = LiquidTheme.colors
    val fgColor = if (emphasized) colors.accent else colors.secondaryText
    val fillColor = if (emphasized) colors.accentFill else colors.subtleSurface
    val borderColor = if (emphasized) colors.accentBorder else colors.hairline

    Row(
        modifier = modifier
            .clip(CircleShape)
            .background(fillColor)
            .border(width = LiquidMetrics.hairlineWidth, color = borderColor, shape = CircleShape)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = fgColor,
                modifier = Modifier.size(13.dp),
            )
        }
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium.tabular(),
            color = fgColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * Quiet typographic section header with optional tabular trailing caption.
 */
@Composable
fun LiquidSectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    trailing: String? = null,
) {
    val colors = LiquidTheme.colors
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall.copy(fontSize = 14.sp),
            color = colors.secondaryText,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(
            modifier = Modifier
                .weight(1f)
                .widthIn(min = 8.dp),
        )
        if (!trailing.isNullOrEmpty()) {
            Text(
                text = trailing,
                style = MaterialTheme.typography.labelMedium.tabular(),
                color = colors.tertiaryText,
                maxLines = 1,
            )
        }
    }
}

/**
 * Visual tone for [LiquidSelectionPill] and [LiquidSegmentedControl].
 */
enum class LiquidSelectionPillTone {
    Standard,
    DarkOverlay,
}

/**
 * Crisp non-obscuring selection pill rendered strictly beneath foreground text and digits.
 */
@Composable
fun LiquidSelectionPill(
    modifier: Modifier = Modifier,
    tone: LiquidSelectionPillTone = LiquidSelectionPillTone.Standard,
) {
    val colors = LiquidTheme.colors
    val shadowColor = Color.Black.copy(alpha = .32f)
    if (tone == LiquidSelectionPillTone.Standard) {
        Box(modifier.glassControl(GlassControl.Selection))
        return
    }
    Box(
        modifier = modifier
            .shadow(
                elevation = 6.dp,
                shape = CircleShape,
                ambientColor = shadowColor,
                spotColor = shadowColor,
            )
            .clip(CircleShape)
            .background(colors.darkChromeSelectedPill)
            .border(width = LiquidMetrics.hairlineWidth, color = Color.White.copy(.32f), shape = CircleShape),
    )
}

/**
 * Minimalist segmented control with a crisp spring-animated [LiquidSelectionPill] strictly
 * beneath foreground labels. Pass `selected = null` to show no active pill (e.g. non-preset zoom).
 */
@Composable
fun <T> LiquidSegmentedControl(
    options: List<T>,
    selected: T?,
    labelOf: (T) -> String,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    tone: LiquidSelectionPillTone = LiquidSelectionPillTone.Standard,
) {
    if (options.isEmpty()) return

    val colors = LiquidTheme.colors
    val haptic = LocalHapticFeedback.current
    val trackFill = when (tone) {
        LiquidSelectionPillTone.Standard -> colors.glassCardSurface
        LiquidSelectionPillTone.DarkOverlay -> colors.darkChromeTrack
    }
    val trackBorder = when (tone) {
        LiquidSelectionPillTone.Standard -> colors.hairline
        LiquidSelectionPillTone.DarkOverlay -> Color.White.copy(alpha = 0.18f)
    }
    val itemSpacing = 4.dp
    val selectedIndex = if (selected != null) options.indexOf(selected) else -1

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = LiquidMetrics.dockControlMinHeight)
            .liquidSurface(
                CircleShape,
                trackFill,
                if (tone == LiquidSelectionPillTone.Standard) LocalGlassSource.current else null,
            )
            .border(width = LiquidMetrics.hairlineWidth, color = trackBorder, shape = CircleShape)
            .padding(4.dp),
    ) {
        val totalGap = itemSpacing * (options.size - 1)
        val segmentWidth = ((maxWidth - totalGap) / options.size).coerceAtLeast(1.dp)

        if (selectedIndex >= 0) {
            val pillOffsetX by animateDpAsState(
                targetValue = (segmentWidth + itemSpacing) * selectedIndex,
                animationSpec = spring(
                    dampingRatio = 0.68f,
                    stiffness = Spring.StiffnessMediumLow,
                ),
                label = "segmentedPillOffset",
            )
            LiquidSelectionPill(
                tone = tone,
                modifier = Modifier
                    .offset(x = pillOffsetX)
                    .width(segmentWidth)
                    .height(LiquidMetrics.dockItemMinHeight),
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(itemSpacing),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            options.forEach { option ->
                val isSelected = selected != null && option == selected
                val fgColor by animateColorAsState(
                    targetValue = when (tone) {
                        LiquidSelectionPillTone.Standard ->
                            if (isSelected) colors.accent else colors.secondaryText
                        LiquidSelectionPillTone.DarkOverlay ->
                            if (isSelected) colors.darkChromeSelectedForeground else Color.White.copy(alpha = 0.92f)
                    },
                    label = "segmentFg",
                )
                val fontWeight = when {
                    tone == LiquidSelectionPillTone.DarkOverlay && isSelected -> FontWeight.Bold
                    isSelected -> FontWeight.SemiBold
                    tone == LiquidSelectionPillTone.DarkOverlay -> FontWeight.SemiBold
                    else -> FontWeight.Medium
                }

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(LiquidMetrics.dockItemMinHeight)
                        .clip(CircleShape)
                        .semantics { this.selected = isSelected }
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            role = Role.Tab,
                        ) {
                            if (!isSelected) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onSelect(option)
                            }
                        }
                        .padding(horizontal = 10.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = labelOf(option),
                        style = MaterialTheme.typography.bodyMedium.copy(
                            fontSize = 14.sp,
                            fontWeight = fontWeight,
                        ).tabular(),
                        color = fgColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

/**
 * Shared empty state for account, result and camera views.
 */
@Composable
fun LiquidEmptyState(
    icon: ImageVector,
    title: String,
    message: String,
    modifier: Modifier = Modifier,
) {
    val colors = LiquidTheme.colors
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(
                vertical = 36.dp,
                horizontal = LiquidMetrics.pageHorizontalPadding,
            ),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = colors.accent,
            modifier = Modifier.size(44.dp),
        )
        Text(
            text = title,
            style = MaterialTheme.typography.headlineSmall,
            color = colors.primaryText,
            textAlign = TextAlign.Center,
        )
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            color = colors.secondaryText,
            textAlign = TextAlign.Center,
            modifier = Modifier.widthIn(max = 300.dp),
        )
    }
}

/**
 * Floating toast for brief status feedback.
 */
@Composable
fun LiquidToastPill(
    message: String,
    modifier: Modifier = Modifier,
    darkChrome: Boolean = false,
) {
    val colors = LiquidTheme.colors
    val fillColor = if (darkChrome) colors.darkChromeGlassCapsule else colors.glassCapsuleSurface
    val borderColor = if (darkChrome) colors.darkChromeBorder else colors.hairline
    val textColor = if (darkChrome) Color.White else colors.primaryText
    Box(
        modifier = modifier
            .defaultMinSize(minHeight = 44.dp)
            .liquidSurface(CircleShape, fillColor, if (darkChrome) null else LocalGlassSource.current, floating = true)
            .border(width = LiquidMetrics.hairlineWidth, color = borderColor, shape = CircleShape)
            .padding(horizontal = 20.dp, vertical = 11.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium.copy(
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
            ),
            color = textColor,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * Inline info or warning notice.
 */
@Composable
fun LiquidNoticeBox(
    message: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    tint: Color = LiquidTheme.colors.primaryText,
    textColor: Color = LiquidTheme.colors.secondaryText,
    fillColor: Color = LiquidTheme.colors.subtleSurface,
    borderColor: Color = LiquidTheme.colors.hairline,
) {
    val shape = RoundedCornerShape(LiquidMetrics.cornerRadiusControl)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(fillColor)
            .border(width = LiquidMetrics.hairlineWidth, color = borderColor, shape = shape)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = tint,
                modifier = Modifier
                    .padding(top = 1.dp)
                    .size(16.dp),
            )
        }
        Text(
            text = message,
            style = MaterialTheme.typography.bodySmall,
            color = textColor,
        )
    }
}

@Immutable
data class LiquidTabItem(
    val key: String,
    val label: String,
    val icon: ImageVector,
)

/**
 * Monospaced diagnostic metadata chip (`HTTP 200`, `code 0`, `120 ms`, strategy id).
 */
@Composable
fun DiagnosticCodeChip(
    text: String,
    modifier: Modifier = Modifier,
    warning: Boolean = false,
    useElevatedNeutralSurface: Boolean = false,
) {
    val colors = LiquidTheme.colors
    val fgColor = if (warning) colors.warning else colors.secondaryText
    val bgColor = when {
        warning -> colors.warningFill
        useElevatedNeutralSurface -> colors.elevatedSurface
        else -> colors.subtleSurface
    }
    val borderColor = if (warning) colors.warningBorder else colors.hairline

    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall.monospaced(),
        color = fgColor,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier
            .clip(CircleShape)
            .background(bgColor)
            .border(width = 0.6.dp, color = borderColor, shape = CircleShape)
            .padding(horizontal = 8.dp, vertical = 3.dp),
    )
}

/**
 * Exact Kotlin port of iOS `LiquidPalette.editionDisplayName(forHost:)`.
 */
fun editionDisplayName(host: String): String {
    val normalized = normalizeHost(host)
    if (normalized.isEmpty()) return "雨课堂"

    val hostWithoutPort = stripPort(normalized)
    return when (hostWithoutPort) {
        "www.yuketang.cn", "yuketang.cn" -> "雨课堂"
        "pro.yuketang.cn" -> "雨课堂 Pro"
        "changjiang.yuketang.cn" -> "长江雨课堂"
        "huanghe.yuketang.cn" -> "黄河雨课堂"
        "www.xuetangx.com", "xuetangx.com" -> "学堂在线"
        "127.0.0.1", "localhost", "::1" -> "本地演练"
        else -> when {
            hostWithoutPort.endsWith(".yuketang.cn") -> "雨课堂校内版"
            hostWithoutPort.endsWith(".xuetangx.com") -> "学堂在线"
            else -> "自定义站点"
        }
    }
}

private fun normalizeHost(raw: String): String {
    var value = raw.trim().lowercase()
    val schemeIdx = value.indexOf("://")
    if (schemeIdx >= 0) {
        value = value.substring(schemeIdx + 3)
    }
    val slashIdx = value.indexOf('/')
    if (slashIdx >= 0) {
        value = value.substring(0, slashIdx)
    }
    val queryIdx = value.indexOf('?')
    if (queryIdx >= 0) {
        value = value.substring(0, queryIdx)
    }
    return value.trim()
}

private fun stripPort(host: String): String {
    if (host.startsWith("[")) {
        val closing = host.indexOf(']')
        return if (closing > 0) host.substring(1, closing) else host
    }
    val lastColon = host.lastIndexOf(':')
    if (lastColon > 0 && host.indexOf(':') == lastColon) {
        return host.substring(0, lastColon)
    }
    return host
}
