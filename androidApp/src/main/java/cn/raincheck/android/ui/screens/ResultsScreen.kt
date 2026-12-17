package cn.raincheck.android.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.FlowRowScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CheckCircleOutline
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.FindInPage
import androidx.compose.material.icons.automirrored.rounded.HelpOutline
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.IosShare
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.PersonOff
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material.icons.rounded.WifiOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import cn.raincheck.android.ui.components.DiagnosticCodeChip
import cn.raincheck.android.ui.components.LiquidCapsulePill
import cn.raincheck.android.ui.components.LiquidElevatedCard
import cn.raincheck.android.ui.components.LiquidEmptyState
import cn.raincheck.android.ui.components.LiquidSecondaryButton
import cn.raincheck.android.ui.components.LiquidSectionHeader
import cn.raincheck.android.ui.components.LiquidSegmentedControl
import cn.raincheck.android.ui.components.editionDisplayName
import cn.raincheck.android.ui.components.GlassControl
import cn.raincheck.android.ui.components.glassControl
import cn.raincheck.android.ui.theme.LiquidColors
import cn.raincheck.android.ui.theme.LiquidMetrics
import cn.raincheck.android.ui.theme.LiquidTheme
import cn.raincheck.android.ui.theme.monospaced
import cn.raincheck.android.ui.theme.tabular
import cn.raincheck.android.viewmodel.RainCheckUiState
import cn.raincheck.android.viewmodel.RainCheckViewModel
import cn.raincheck.core.CheckInHistoryEntry
import cn.raincheck.core.SignResult
import cn.raincheck.core.SignState
import cn.raincheck.core.StrategyAttempt
import cn.raincheck.core.TicketKind
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class RecordsViewMode(val label: String) {
    CURRENT("当前批次"),
    HISTORY("历史记录"),
}

private enum class RecordFilter(val label: String) {
    ALL("全部"),
    SUCCEEDED("成功"),
    FAILED("失败"),
}

private sealed interface RecordsDeleteDialogTarget {
    data object ClearCurrent : RecordsDeleteDialogTarget
    data object ClearAllHistory : RecordsDeleteDialogTarget
    data class DeleteHistoryEntry(val entry: CheckInHistoryEntry) : RecordsDeleteDialogTarget
}

@Composable
fun ResultsScreen(
    state: RainCheckUiState,
    vm: RainCheckViewModel,
    modifier: Modifier = Modifier,
) {
    val colors = LiquidTheme.colors
    val context = LocalContext.current

    var viewMode by rememberSaveable {
        mutableStateOf(
            if (state.results.isEmpty() && state.history.isNotEmpty()) RecordsViewMode.HISTORY
            else RecordsViewMode.CURRENT,
        )
    }
    var filter by rememberSaveable { mutableStateOf(RecordFilter.ALL) }
    var expandedResultIds by remember { mutableStateOf(setOf<String>()) }
    var expandedHistoryIds by remember { mutableStateOf(setOf<String>()) }
    var expandedHistoryTraceKeys by remember { mutableStateOf(setOf<String>()) }
    var deleteDialogTarget by remember { mutableStateOf<RecordsDeleteDialogTarget?>(null) }

    val succeededCount = remember(state.results) {
        state.results.count { it.state.isSuccessLike }
    }
    val failedCount = remember(state.results) {
        state.results.count { it.state.isFailureLike }
    }
    val filteredResults = remember(state.results, filter) {
        when (filter) {
            RecordFilter.ALL -> state.results
            RecordFilter.SUCCEEDED -> state.results.filter { it.state.isSuccessLike }
            RecordFilter.FAILED -> state.results.filter { it.state.isFailureLike }
        }
    }
    val canRetryFailed = failedCount > 0 && state.lastBatchTicket != null
    val canShowToolbarActions = when (viewMode) {
        RecordsViewMode.CURRENT -> state.results.isNotEmpty()
        RecordsViewMode.HISTORY -> state.history.isNotEmpty()
    }

    val currentEmptyMessage = remember(state.results.size, state.history.size) {
        when {
            state.results.isNotEmpty() -> "切换上方筛选条件查看其他结果。"
            state.history.isNotEmpty() ->
                "当前会话尚未执行新的签到，可切换至「历史记录」查看已保留的 ${state.history.size} 条记录。"
            else -> "完成签到或演练后，可在这里查看每个账号的结果。"
        }
    }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .statusBarsPadding(),
        contentPadding = PaddingValues(
            start = LiquidMetrics.pageHorizontalPadding,
            end = LiquidMetrics.pageHorizontalPadding,
            top = 14.dp,
            bottom = LiquidMetrics.scrollBottomPadding,
        ),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // 顶部大标题 + 导出/清空操作按钮
        item(key = "records_top_bar") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "记录",
                    style = MaterialTheme.typography.headlineLarge,
                    color = colors.primaryText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )

                if (canShowToolbarActions) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TopToolbarCircleButton(
                            icon = Icons.Rounded.IosShare,
                            contentDescription = if (viewMode == RecordsViewMode.CURRENT) {
                                "导出当前批次脱敏记录"
                            } else {
                                "导出全部脱敏历史记录"
                            },
                            tint = colors.primaryText,
                            onClick = {
                                if (viewMode == RecordsViewMode.CURRENT) {
                                    vm.exportCurrentBatch()
                                } else {
                                    vm.exportAllHistory()
                                }
                            },
                        )

                        TopToolbarCircleButton(
                            icon = Icons.Rounded.DeleteOutline,
                            contentDescription = if (viewMode == RecordsViewMode.CURRENT) {
                                "清空当前批次记录"
                            } else {
                                "清空全部历史记录"
                            },
                            tint = colors.destructive,
                            onClick = {
                                deleteDialogTarget = if (viewMode == RecordsViewMode.CURRENT) {
                                    RecordsDeleteDialogTarget.ClearCurrent
                                } else {
                                    RecordsDeleteDialogTarget.ClearAllHistory
                                }
                            },
                        )
                    }
                }
            }
        }

        // 主视图切换：当前批次 | 历史记录
        item(key = "records_mode_segment") {
            LiquidSegmentedControl(
                options = RecordsViewMode.entries,
                selected = viewMode,
                labelOf = { mode ->
                    when (mode) {
                        RecordsViewMode.CURRENT ->
                            if (state.results.isEmpty()) mode.label else "${mode.label} ${state.results.size}"
                        RecordsViewMode.HISTORY ->
                            if (state.history.isEmpty()) mode.label else "${mode.label} ${state.history.size}"
                    }
                },
                onSelect = { viewMode = it },
                modifier = Modifier.padding(bottom = 8.dp),
            )
        }

        when (viewMode) {
            RecordsViewMode.CURRENT -> {
                if (state.results.isNotEmpty()) {
                    item(key = "current_filter_segment") {
                        BatchSummary(
                            total = state.results.size,
                            succeeded = succeededCount,
                            failed = failedCount,
                            selected = filter,
                            onFilter = { filter = it },
                        )
                    }
                }

                if (canRetryFailed) {
                    item(key = "current_retry_failed") {
                        LiquidSecondaryButton(
                            text = "重试失败项（$failedCount）",
                            icon = Icons.Rounded.Refresh,
                            enabled = !state.isCheckingIn,
                            fullWidth = true,
                            onClick = vm::retryFailed,
                            modifier = Modifier.padding(bottom = 8.dp),
                        )
                    }
                }

                if (filteredResults.isEmpty()) {
                    item(key = "current_empty") {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 12.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(16.dp),
                        ) {
                            LiquidEmptyState(
                                icon = Icons.Rounded.FindInPage,
                                title = if (state.results.isEmpty()) "还没有签到记录" else "当前筛选无记录",
                                message = currentEmptyMessage,
                            )

                            if (state.results.isEmpty() && state.history.isNotEmpty()) {
                                LiquidSecondaryButton(
                                    text = "查看历史记录（${state.history.size}）",
                                    icon = Icons.Rounded.History,
                                    fullWidth = false,
                                    onClick = { viewMode = RecordsViewMode.HISTORY },
                                )
                            }
                        }
                    }
                } else {
                    itemsIndexed(
                        items = filteredResults,
                        key = { index, item -> "current|${item.id}|$index" },
                    ) { _, result ->
                        val isExpanded = result.id in expandedResultIds
                        CurrentBatchResultRow(
                            result = result,
                            isExpanded = isExpanded,
                            onToggleExpand = {
                                expandedResultIds = if (isExpanded) {
                                    expandedResultIds - result.id
                                } else {
                                    expandedResultIds + result.id
                                }
                            },
                            onCopyDiagnostic = {
                                copyTextToClipboard(
                                    context = context,
                                    label = "RainCheck 诊断日志",
                                    text = result.diagnosticReportText,
                                )
                                vm.showToast("已复制诊断日志")
                            },
                            onDelete = {
                                expandedResultIds = expandedResultIds - result.id
                                vm.deleteResult(result.id)
                            },
                        )
                    }
                }
            }

            RecordsViewMode.HISTORY -> {
                if (state.history.isEmpty()) {
                    item(key = "history_empty") {
                        LiquidEmptyState(
                            icon = Icons.Rounded.History,
                            title = "暂无历史记录",
                            message = "这里会保存各次签到的脱敏结果和请求日志。",
                            modifier = Modifier.padding(top = 20.dp),
                        )
                    }
                } else {
                    itemsIndexed(
                        items = state.history,
                        key = { index, entry -> "history|${entry.id}|$index" },
                    ) { _, entry ->
                        val isExpanded = entry.id in expandedHistoryIds
                        HistoryEntryCard(
                            entry = entry,
                            isExpanded = isExpanded,
                            expandedTraceKeys = expandedHistoryTraceKeys,
                            onToggleExpand = {
                                expandedHistoryIds = if (isExpanded) {
                                    expandedHistoryIds - entry.id
                                } else {
                                    expandedHistoryIds + entry.id
                                }
                            },
                            onToggleTrace = { traceKey ->
                                expandedHistoryTraceKeys = if (traceKey in expandedHistoryTraceKeys) {
                                    expandedHistoryTraceKeys - traceKey
                                } else {
                                    expandedHistoryTraceKeys + traceKey
                                }
                            },
                            onSetAllTraces = { keys, expand ->
                                expandedHistoryTraceKeys = if (expand) {
                                    expandedHistoryTraceKeys + keys
                                } else {
                                    expandedHistoryTraceKeys - keys
                                }
                            },
                            onCopyReport = {
                                copyTextToClipboard(
                                    context = context,
                                    label = "RainCheck 历史诊断与日志",
                                    text = entry.diagnosticReportText,
                                )
                                vm.showToast("已复制历史批次诊断与完整日志")
                            },
                            onExportJson = { vm.exportHistoryEntry(entry) },
                            onRequestDelete = {
                                deleteDialogTarget = RecordsDeleteDialogTarget.DeleteHistoryEntry(entry)
                            },
                        )
                    }
                }
            }
        }
    }

    // 3 组破坏性操作确认弹窗（与 iOS RecordsView.confirmationDialog 100% 文案对齐）
    deleteDialogTarget?.let { target ->
        val (title, message, confirmLabel) = when (target) {
            RecordsDeleteDialogTarget.ClearCurrent -> Triple(
                "清空当前批次记录？",
                "仅清除当前批次视图，已持久化的历史记录不受影响。",
                "清空当前批次",
            )
            RecordsDeleteDialogTarget.ClearAllHistory -> Triple(
                "清空全部历史记录（${state.history.size} 条）？",
                "将删除本地保存的全部 ${state.history.size} 条签到历史与请求日志，此操作不可撤销。",
                "清空全部历史",
            )
            is RecordsDeleteDialogTarget.DeleteHistoryEntry -> Triple(
                "删除该条历史记录？",
                "将删除 ${formatShortTimestamp(target.entry.createdAtMs)} 的「${target.entry.ticketSummary}」及其全部账号日志，此操作不可撤销。",
                "删除该条历史",
            )
        }

        AlertDialog(
            onDismissRequest = { deleteDialogTarget = null },
            shape = RoundedCornerShape(LiquidMetrics.cornerRadiusCard),
            containerColor = colors.elevatedSurface,
            titleContentColor = colors.primaryText,
            textContentColor = colors.secondaryText,
            title = {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                )
            },
            text = {
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodyMedium,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        deleteDialogTarget = null
                        when (target) {
                            RecordsDeleteDialogTarget.ClearCurrent -> {
                                expandedResultIds = emptySet()
                                vm.clearResults()
                            }
                            RecordsDeleteDialogTarget.ClearAllHistory -> {
                                expandedHistoryIds = emptySet()
                                expandedHistoryTraceKeys = emptySet()
                                vm.clearHistory()
                            }
                            is RecordsDeleteDialogTarget.DeleteHistoryEntry -> {
                                val prefix = "${target.entry.id}|"
                                expandedHistoryIds = expandedHistoryIds - target.entry.id
                                expandedHistoryTraceKeys = expandedHistoryTraceKeys.filterNotTo(mutableSetOf()) {
                                    it.startsWith(prefix)
                                }
                                vm.deleteHistoryEntry(target.entry.id)
                            }
                        }
                    },
                ) {
                    Text(
                        text = confirmLabel,
                        style = MaterialTheme.typography.labelLarge,
                        color = colors.destructive,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteDialogTarget = null }) {
                    Text(
                        text = "取消",
                        style = MaterialTheme.typography.labelLarge,
                        color = colors.secondaryText,
                    )
                }
            },
        )
    }
}

// ------------------------------------------------------------------ 顶部工具按钮

@Composable
private fun TopToolbarCircleButton(
    icon: ImageVector,
    contentDescription: String,
    tint: Color,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(46.dp)
            .glassControl(GlassControl.Secondary)
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = tint,
            modifier = Modifier.size(19.dp),
        )
    }
}

@Composable
private fun BatchSummary(
    total: Int,
    succeeded: Int,
    failed: Int,
    selected: RecordFilter,
    onFilter: (RecordFilter) -> Unit,
) {
    val colors = LiquidTheme.colors
    LiquidElevatedCard(contentPadding = PaddingValues(6.dp)) {
        Row(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            RecordFilter.entries.forEach { filter ->
                val (count, tint) = when (filter) {
                    RecordFilter.ALL -> total to colors.accent
                    RecordFilter.SUCCEEDED -> succeeded to colors.success
                    RecordFilter.FAILED -> failed to colors.destructive
                }
                val active = filter == selected
                val fill by animateColorAsState(if (active) tint.copy(.12f) else Color.Transparent, label = "filter")
                val outline by animateColorAsState(if (active) tint.copy(.26f) else Color.Transparent, label = "outline")
                val shape = RoundedCornerShape(22.dp)
                Column(
                    Modifier.weight(1f).clip(shape).background(fill).border(1.dp, outline, shape)
                        .selectable(active, role = Role.Tab) { onFilter(filter) }
                        .padding(vertical = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Text(count.toString(), style = MaterialTheme.typography.headlineSmall.tabular(), color = tint)
                    Text(
                        filter.label, style = MaterialTheme.typography.labelMedium,
                        color = if (active) colors.primaryText else colors.secondaryText,
                    )
                }
            }
        }
    }
}


@Composable
private fun CurrentBatchResultRow(
    result: SignResult,
    isExpanded: Boolean,
    onToggleExpand: () -> Unit,
    onCopyDiagnostic: () -> Unit,
    onDelete: () -> Unit,
) {
    val colors = LiquidTheme.colors
    val isFailureLike = result.state.isFailureLike
    val statusFg = currentStatusForegroundColor(result.state, colors)
    val statusFill = currentStatusFillColor(result.state, colors)
    val statusBorder = currentStatusBorderColor(result.state, colors)
    val chevronRotation by animateFloatAsState(
        targetValue = if (isExpanded) 180f else 0f,
        animationSpec = spring(dampingRatio = 0.86f, stiffness = Spring.StiffnessMediumLow),
        label = "resultRowChevron",
    )

    LiquidElevatedCard(
        modifier = Modifier
            .fillMaxWidth()
            .animateContentSize(
                animationSpec = spring(dampingRatio = 0.88f, stiffness = Spring.StiffnessMediumLow),
            ),
        borderColor = if (isFailureLike) colors.warningBorder else colors.hairline,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onToggleExpand)
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(statusFill)
                        .border(width = LiquidMetrics.hairlineWidth, color = statusBorder, shape = CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = result.state.statusIcon(),
                        contentDescription = null,
                        tint = statusFg,
                        modifier = Modifier.size(18.dp),
                    )
                }

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Text(
                        text = result.accountLabel,
                        style = MaterialTheme.typography.titleSmall,
                        color = colors.primaryText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        StatusBadgePill(
                            text = result.state.displayTitle,
                            foreground = statusFg,
                            fill = statusFill,
                            border = statusBorder,
                        )

                        if (result.host.isNotEmpty()) {
                            Text(
                                text = editionDisplayName(result.host),
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.tertiaryText,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }

                Column(
                    horizontalAlignment = Alignment.End,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = "${result.elapsedMs} ms",
                        style = MaterialTheme.typography.labelSmall.monospaced(),
                        color = colors.secondaryText,
                        maxLines = 1,
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(colors.subtleSurface)
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                    )

                    Icon(
                        imageVector = Icons.Rounded.KeyboardArrowDown,
                        contentDescription = if (isExpanded) "收起详情" else "展开详情",
                        tint = colors.tertiaryText,
                        modifier = Modifier
                            .size(18.dp)
                            .rotate(chevronRotation),
                    )
                }
            }

            Text(
                text = result.diagnosticReason,
                style = MaterialTheme.typography.bodySmall,
                color = if (isFailureLike) colors.primaryText else colors.secondaryText,
                maxLines = if (isExpanded) Int.MAX_VALUE else 3,
                overflow = TextOverflow.Ellipsis,
            )

            ResultDiagnosticChips(
                result = result,
                useElevatedNeutralSurface = false,
            )
        }

        AnimatedVisibility(
            visible = isExpanded,
            enter = expandVertically(
                animationSpec = spring(dampingRatio = 0.88f, stiffness = Spring.StiffnessMediumLow),
            ) + fadeIn(),
            exit = shrinkVertically(
                animationSpec = spring(dampingRatio = 0.88f, stiffness = Spring.StiffnessMediumLow),
            ) + fadeOut(),
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = 16.dp),
                    thickness = LiquidMetrics.hairlineWidth,
                    color = colors.hairline,
                )

                CurrentBatchAttemptTraceSection(
                    result = result,
                    onCopyDiagnostic = onCopyDiagnostic,
                    onDelete = onDelete,
                )
            }
        }
    }
}

@Composable
private fun CurrentBatchAttemptTraceSection(
    result: SignResult,
    onCopyDiagnostic: () -> Unit,
    onDelete: () -> Unit,
) {
    val colors = LiquidTheme.colors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (result.host.isNotEmpty()) {
            Text(
                text = "${editionDisplayName(result.host)} · ${result.host}",
                style = MaterialTheme.typography.labelSmall,
                color = colors.tertiaryText,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LiquidCapsulePill(
                text = "复制诊断",
                icon = Icons.Rounded.ContentCopy,
                foregroundColor = colors.accent,
                fillColor = colors.accentFill,
                borderColor = colors.accentBorder,
                onClick = onCopyDiagnostic,
            )

            LiquidCapsulePill(
                text = "删除",
                icon = Icons.Rounded.DeleteOutline,
                foregroundColor = colors.destructive,
                fillColor = colors.destructiveFill,
                borderColor = colors.destructiveBorder,
                onClick = onDelete,
            )
        }

        if (result.attempts.isEmpty()) {
            Text(
                text = "无网络请求链路（${result.diagnosticReason}）",
                style = MaterialTheme.typography.labelMedium.monospaced(),
                color = colors.tertiaryText,
            )
        } else {
            result.attempts.forEachIndexed { index, attempt ->
                AttemptTraceCard(attempt = attempt, index = index)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AttemptTraceCard(
    attempt: StrategyAttempt,
    index: Int,
) {
    val colors = LiquidTheme.colors
    val methodText = attempt.effectiveMethod.trim()
    val headerTitle = if (methodText.isNotEmpty()) {
        "#${index + 1} ${attempt.strategy} · $methodText"
    } else {
        "#${index + 1} ${attempt.strategy}"
    }
    val trimmedMessage = attempt.message?.trim().orEmpty()
    val trimmedUrl = attempt.effectiveUrl.trim()
    val trimmedFinalUrl = attempt.finalUrl?.trim().orEmpty()
    val trimmedSnippet = attempt.rawSnippet?.trim().orEmpty()
        .ifEmpty { attempt.responseBody?.trim().orEmpty() }
    val traceShape = RoundedCornerShape(LiquidMetrics.cornerRadiusTrace)
    val snippetShape = RoundedCornerShape(LiquidMetrics.cornerRadiusSnippet)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(traceShape)
            .background(colors.subtleSurface)
            .border(width = 0.5.dp, color = colors.hairline, shape = traceShape)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = headerTitle,
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold).monospaced(),
                color = colors.primaryText,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )

            Text(
                text = "${attempt.elapsedMs} ms",
                style = MaterialTheme.typography.labelSmall.monospaced(),
                color = colors.tertiaryText,
                maxLines = 1,
            )
        }

        if (attempt.httpStatus != null || attempt.code != null) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                attempt.httpStatus?.let { status ->
                    DiagnosticCodeChip(
                        text = if (status > 0) "HTTP $status" else "网络错误",
                        warning = status < 0 || status >= 400,
                    )
                }
                attempt.code?.let { code ->
                    DiagnosticCodeChip(
                        text = "code $code",
                        warning = code != 0,
                    )
                }
            }
        }

        if (trimmedMessage.isNotEmpty()) {
            SelectionContainer {
                Text(
                    text = trimmedMessage,
                    style = MaterialTheme.typography.labelSmall.monospaced(),
                    color = colors.primaryText,
                )
            }
        }

        if (trimmedUrl.isNotEmpty()) {
            Text(
                text = trimmedUrl,
                style = MaterialTheme.typography.labelSmall.monospaced(),
                color = colors.tertiaryText,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }

        if (trimmedFinalUrl.isNotEmpty() && trimmedFinalUrl != trimmedUrl) {
            Text(
                text = "重定向 → $trimmedFinalUrl",
                style = MaterialTheme.typography.labelSmall.monospaced(),
                color = colors.secondaryText,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }

        if (trimmedSnippet.isNotEmpty() && trimmedSnippet != trimmedMessage) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(snippetShape)
                    .background(colors.elevatedSurface)
                    .border(width = 0.5.dp, color = colors.hairline, shape = snippetShape)
                    .padding(8.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(
                    text = "响应片段",
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.tertiaryText,
                )
                SelectionContainer {
                    Text(
                        text = trimmedSnippet,
                        style = MaterialTheme.typography.labelSmall.monospaced(),
                        color = colors.secondaryText,
                    )
                }
            }
        }
    }
}

// ------------------------------------------------------------------ 持久化历史记录卡片

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
private fun HistoryEntryCard(
    entry: CheckInHistoryEntry,
    isExpanded: Boolean,
    expandedTraceKeys: Set<String>,
    onToggleExpand: () -> Unit,
    onToggleTrace: (String) -> Unit,
    onSetAllTraces: (List<String>, Boolean) -> Unit,
    onCopyReport: () -> Unit,
    onExportJson: () -> Unit,
    onRequestDelete: () -> Unit,
) {
    val colors = LiquidTheme.colors
    val haptic = LocalHapticFeedback.current
    val hasFailure = !entry.dryRun && entry.failedCount > 0
    val totalTraces = remember(entry.results) { entry.results.sumOf { it.attempts.size } }
    var showLongPressMenu by remember { mutableStateOf(false) }

    val chevronRotation by animateFloatAsState(
        targetValue = if (isExpanded) 180f else 0f,
        animationSpec = spring(dampingRatio = 0.86f, stiffness = Spring.StiffnessMediumLow),
        label = "historyEntryChevron",
    )

    Box(modifier = Modifier.fillMaxWidth()) {
        LiquidElevatedCard(
            modifier = Modifier
                .fillMaxWidth()
                .animateContentSize(
                    animationSpec = spring(dampingRatio = 0.88f, stiffness = Spring.StiffnessMediumLow),
                ),
            borderColor = if (hasFailure) colors.destructiveBorder else colors.hairline,
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .combinedClickable(
                        onClick = onToggleExpand,
                        onLongClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            showLongPressMenu = true
                        },
                    )
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = formatShortTimestamp(entry.createdAtMs),
                            style = MaterialTheme.typography.labelMedium.monospaced(),
                            color = colors.secondaryText,
                            maxLines = 1,
                        )

                        HistoryKindBadge(entry = entry)
                    }

                    Text(
                        text = entry.ticketSummary,
                        style = MaterialTheme.typography.titleSmall,
                        color = colors.primaryText,
                        maxLines = if (isExpanded) Int.MAX_VALUE else 2,
                        overflow = TextOverflow.Ellipsis,
                    )

                    val host = entry.ticketHost
                    if (!host.isNullOrEmpty()) {
                        Text(
                            text = "${editionDisplayName(host)} · $host",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.tertiaryText,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        HistoryOutcomeChips(entry = entry)

                        if (totalTraces > 0) {
                            Text(
                                text = "$totalTraces 条日志",
                                style = MaterialTheme.typography.labelSmall.tabular(),
                                color = colors.tertiaryText,
                                maxLines = 1,
                                modifier = Modifier.align(Alignment.CenterVertically),
                            )
                        }
                    }
                }

                Column(
                    horizontalAlignment = Alignment.End,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(30.dp)
                            .clip(CircleShape)
                            .background(colors.destructiveFill)
                            .border(width = 0.6.dp, color = colors.destructiveBorder, shape = CircleShape)
                            .clickable(role = Role.Button, onClick = onRequestDelete),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.DeleteOutline,
                            contentDescription = "删除该条历史记录",
                            tint = colors.destructive,
                            modifier = Modifier.size(16.dp),
                        )
                    }

                    Box(
                        modifier = Modifier
                            .size(width = 30.dp, height = 24.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(role = Role.Button, onClick = onToggleExpand),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.KeyboardArrowDown,
                            contentDescription = if (isExpanded) "收起历史详情" else "展开历史详情",
                            tint = colors.tertiaryText,
                            modifier = Modifier
                                .size(18.dp)
                                .rotate(chevronRotation),
                        )
                    }
                }
            }

            AnimatedVisibility(
                visible = isExpanded,
                enter = expandVertically(
                    animationSpec = spring(dampingRatio = 0.88f, stiffness = Spring.StiffnessMediumLow),
                ) + fadeIn(),
                exit = shrinkVertically(
                    animationSpec = spring(dampingRatio = 0.88f, stiffness = Spring.StiffnessMediumLow),
                ) + fadeOut(),
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    HorizontalDivider(
                        modifier = Modifier.padding(horizontal = 16.dp),
                        thickness = LiquidMetrics.hairlineWidth,
                        color = colors.hairline,
                    )

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        HistoryTicketMetadataBox(entry = entry)

                        HistoryActionBar(
                            onCopyReport = onCopyReport,
                            onExportJson = onExportJson,
                            onRequestDelete = onRequestDelete,
                        )

                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            LiquidSectionHeader(
                                title = "账号结果与完整日志",
                                trailing = "共 ${entry.totalCount} 账号",
                            )

                            entry.results.forEachIndexed { index, result ->
                                HistoryAccountResultCard(
                                    entryId = entry.id,
                                    result = result,
                                    index = index,
                                    expandedTraceKeys = expandedTraceKeys,
                                    onToggleTrace = onToggleTrace,
                                    onSetAllTraces = onSetAllTraces,
                                )
                            }
                        }
                    }
                }
            }
        }

        DropdownMenu(
            expanded = showLongPressMenu,
            onDismissRequest = { showLongPressMenu = false },
            offset = DpOffset(x = 16.dp, y = 0.dp),
            containerColor = colors.elevatedSurface,
        ) {
            DropdownMenuItem(
                text = {
                    Text(
                        text = "复制全部诊断与日志",
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.primaryText,
                    )
                },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Rounded.ContentCopy,
                        contentDescription = null,
                        tint = colors.primaryText,
                        modifier = Modifier.size(18.dp),
                    )
                },
                onClick = {
                    showLongPressMenu = false
                    onCopyReport()
                },
            )

            DropdownMenuItem(
                text = {
                    Text(
                        text = "删除该条历史记录",
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.destructive,
                    )
                },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Rounded.DeleteOutline,
                        contentDescription = null,
                        tint = colors.destructive,
                        modifier = Modifier.size(18.dp),
                    )
                },
                onClick = {
                    showLongPressMenu = false
                    onRequestDelete()
                },
            )
        }
    }
}

@Composable
private fun HistoryTicketMetadataBox(entry: CheckInHistoryEntry) {
    val colors = LiquidTheme.colors
    val trimmedRaw = entry.ticketRaw.trim()
    val trimmedHost = entry.ticketHost?.trim()
    val trimmedLesson = entry.ticketLessonId?.trim()
    val trimmedCheckin = entry.ticketCheckinId?.trim()
    val outcomeSummary = if (entry.dryRun) {
        val dryCount = if (entry.dryRunCount > 0) entry.dryRunCount else entry.totalCount
        "演练 $dryCount / 共 ${entry.totalCount} 账号"
    } else {
        "成功 ${entry.succeededCount} · 失败 ${entry.failedCount} · 共 ${entry.totalCount} 账号"
    }
    val boxShape = RoundedCornerShape(14.dp)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(boxShape)
            .background(colors.subtleSurface)
            .border(width = 0.5.dp, color = colors.hairline, shape = boxShape)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = "脱敏二维码与批次信息",
            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
            color = colors.secondaryText,
        )

        MetadataRow(label = "时间", value = formatFullTimestamp(entry.createdAtMs))

        MetadataRow(
            label = "类型",
            value = if (entry.dryRun) {
                "${entry.ticketKind.displayTitle}（模拟演练）"
            } else {
                entry.ticketKind.displayTitle
            },
        )

        MetadataRow(label = "结果", value = outcomeSummary)

        if (!trimmedHost.isNullOrEmpty()) {
            MetadataRow(
                label = "站点",
                value = "${editionDisplayName(trimmedHost)} · $trimmedHost",
            )
        }

        if (!trimmedLesson.isNullOrEmpty()) {
            MetadataRow(label = "课堂 ID", value = trimmedLesson)
        }

        if (!trimmedCheckin.isNullOrEmpty()) {
            MetadataRow(label = "签到 ID", value = trimmedCheckin)
        }

        if (trimmedRaw.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = "扫码内容",
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.tertiaryText,
                )
                SelectionContainer {
                    Text(
                        text = trimmedRaw,
                        style = MaterialTheme.typography.labelSmall.monospaced(),
                        color = colors.primaryText,
                    )
                }
            }
        }
    }
}

@Composable
private fun MetadataRow(
    label: String,
    value: String,
) {
    val colors = LiquidTheme.colors
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = colors.tertiaryText,
            maxLines = 1,
        )
        SelectionContainer(modifier = Modifier.weight(1f)) {
            Text(
                text = value,
                style = MaterialTheme.typography.labelSmall.monospaced(),
                color = colors.primaryText,
            )
        }
    }
}

@Composable
private fun HistoryActionBar(
    onCopyReport: () -> Unit,
    onExportJson: () -> Unit,
    onRequestDelete: () -> Unit,
) {
    val colors = LiquidTheme.colors
    val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)

    // 与 iOS ViewThatFits(in: .horizontal) 对齐：宽屏单行排列，窄屏或大字号自动折成两行防挤压截断
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        if (maxWidth >= 336.dp * fontScale) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                LiquidCapsulePill(
                    text = "复制全部诊断",
                    icon = Icons.Rounded.ContentCopy,
                    foregroundColor = colors.accent,
                    fillColor = colors.accentFill,
                    borderColor = colors.accentBorder,
                    minHeight = 36.dp,
                    horizontalPadding = 14.dp,
                    verticalPadding = 8.dp,
                    onClick = onCopyReport,
                )
                LiquidCapsulePill(
                    text = "导出 JSON",
                    icon = Icons.Rounded.IosShare,
                    foregroundColor = colors.primaryText,
                    fillColor = colors.subtleSurface,
                    borderColor = colors.hairline,
                    minHeight = 36.dp,
                    horizontalPadding = 14.dp,
                    verticalPadding = 8.dp,
                    onClick = onExportJson,
                )
                LiquidCapsulePill(
                    text = "删除",
                    icon = Icons.Rounded.DeleteOutline,
                    foregroundColor = colors.destructive,
                    fillColor = colors.destructiveFill,
                    borderColor = colors.destructiveBorder,
                    minHeight = 36.dp,
                    horizontalPadding = 14.dp,
                    verticalPadding = 8.dp,
                    onClick = onRequestDelete,
                )
            }
        } else {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    LiquidCapsulePill(
                        text = "复制全部诊断",
                        icon = Icons.Rounded.ContentCopy,
                        foregroundColor = colors.accent,
                        fillColor = colors.accentFill,
                        borderColor = colors.accentBorder,
                        minHeight = 36.dp,
                        horizontalPadding = 12.dp,
                        verticalPadding = 8.dp,
                        onClick = onCopyReport,
                        modifier = Modifier.weight(1f),
                    )
                    LiquidCapsulePill(
                        text = "导出 JSON",
                        icon = Icons.Rounded.IosShare,
                        foregroundColor = colors.primaryText,
                        fillColor = colors.subtleSurface,
                        borderColor = colors.hairline,
                        minHeight = 36.dp,
                        horizontalPadding = 12.dp,
                        verticalPadding = 8.dp,
                        onClick = onExportJson,
                        modifier = Modifier.weight(1f),
                    )
                }
                LiquidCapsulePill(
                    text = "删除",
                    icon = Icons.Rounded.DeleteOutline,
                    foregroundColor = colors.destructive,
                    fillColor = colors.destructiveFill,
                    borderColor = colors.destructiveBorder,
                    minHeight = 36.dp,
                    horizontalPadding = 14.dp,
                    verticalPadding = 8.dp,
                    onClick = onRequestDelete,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
private fun HistoryAccountResultCard(
    entryId: String,
    result: SignResult,
    index: Int,
    expandedTraceKeys: Set<String>,
    onToggleTrace: (String) -> Unit,
    onSetAllTraces: (List<String>, Boolean) -> Unit,
) {
    val colors = LiquidTheme.colors
    val isFailureLike = result.state.isFailureLike
    val statusFg = historyStatusForegroundColor(result.state, colors)
    val statusFill = historyStatusFillColor(result.state, colors)
    val statusBorder = historyStatusBorderColor(result.state, colors)
    val traceKeys = remember(entryId, result.id, index, result.attempts.size) {
        result.attempts.indices.map { attemptIndex -> "$entryId|${result.id}|$index|$attemptIndex" }
    }
    val allTracesExpanded = traceKeys.isNotEmpty() && traceKeys.all { it in expandedTraceKeys }
    val cardShape = RoundedCornerShape(16.dp)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(cardShape)
            .background(colors.subtleSurface)
            .border(
                width = LiquidMetrics.hairlineWidth,
                color = if (isFailureLike) colors.destructiveBorder else colors.hairline,
                shape = cardShape,
            )
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(CircleShape)
                    .background(statusFill)
                    .border(width = 0.65.dp, color = statusBorder, shape = CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = result.state.statusIcon(),
                    contentDescription = null,
                    tint = statusFg,
                    modifier = Modifier.size(15.dp),
                )
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(
                    text = result.accountLabel,
                    style = MaterialTheme.typography.titleSmall,
                    color = colors.primaryText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )

                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    StatusBadgePill(
                        text = result.state.displayTitle,
                        foreground = statusFg,
                        fill = statusFill,
                        border = statusBorder,
                    )

                    if (result.host.isNotEmpty()) {
                        Text(
                            text = result.host,
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.tertiaryText,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            Text(
                text = "${result.elapsedMs} ms",
                style = MaterialTheme.typography.labelSmall.monospaced(),
                color = colors.secondaryText,
                maxLines = 1,
                modifier = Modifier
                    .clip(CircleShape)
                    .background(colors.elevatedSurface)
                    .border(width = 0.5.dp, color = colors.hairline, shape = CircleShape)
                    .padding(horizontal = 8.dp, vertical = 3.dp),
            )
        }

        SelectionContainer {
            Text(
                text = result.diagnosticReason,
                style = MaterialTheme.typography.bodySmall,
                color = if (isFailureLike) colors.primaryText else colors.secondaryText,
            )
        }

        ResultDiagnosticChips(
            result = result,
            useElevatedNeutralSurface = true,
        )

        if (result.attempts.isEmpty()) {
            Text(
                text = "无网络请求链路（${result.diagnosticReason}）",
                style = MaterialTheme.typography.labelSmall.monospaced(),
                color = colors.tertiaryText,
            )
        } else {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "请求日志（${result.attempts.size}）",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold).tabular(),
                        color = colors.secondaryText,
                    )

                    Text(
                        text = if (allTracesExpanded) "收起全部" else "展开全部",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.accent,
                        maxLines = 1,
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(colors.accent.copy(alpha = if (colors.isDark) 0.14f else 0.08f))
                            .clickable(role = Role.Button) {
                                onSetAllTraces(traceKeys, !allTracesExpanded)
                            }
                            .padding(horizontal = 9.dp, vertical = 4.dp),
                    )
                }

                result.attempts.forEachIndexed { attemptIndex, attempt ->
                    val traceKey = traceKeys[attemptIndex]
                    HistoryAttemptDisclosure(
                        attempt = attempt,
                        index = attemptIndex,
                        isExpanded = traceKey in expandedTraceKeys,
                        onToggle = { onToggleTrace(traceKey) },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HistoryAttemptDisclosure(
    attempt: StrategyAttempt,
    index: Int,
    isExpanded: Boolean,
    onToggle: () -> Unit,
) {
    val colors = LiquidTheme.colors
    val methodText = attempt.effectiveMethod.trim()
    val headerTitle = if (methodText.isNotEmpty()) {
        "#${index + 1} ${attempt.strategy} · $methodText"
    } else {
        "#${index + 1} ${attempt.strategy}"
    }
    val trimmedMessage = attempt.message?.trim().orEmpty()
    val trimmedUrl = attempt.effectiveUrl.trim()
    val trimmedFinalUrl = attempt.finalUrl?.trim().orEmpty()
    val trimmedSnippet = attempt.rawSnippet?.trim().orEmpty()
        .ifEmpty { attempt.responseBody?.trim().orEmpty() }
    val cardShape = RoundedCornerShape(LiquidMetrics.cornerRadiusTrace)
    val snippetShape = RoundedCornerShape(LiquidMetrics.cornerRadiusSnippet)

    val chevronRotation by animateFloatAsState(
        targetValue = if (isExpanded) 180f else 0f,
        animationSpec = spring(dampingRatio = 0.88f, stiffness = Spring.StiffnessMediumLow),
        label = "historyAttemptChevron",
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(cardShape)
            .background(colors.elevatedSurface)
            .border(width = 0.6.dp, color = colors.hairline, shape = cardShape)
            .animateContentSize(
                animationSpec = spring(dampingRatio = 0.88f, stiffness = Spring.StiffnessMediumLow),
            ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onToggle)
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = headerTitle,
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold).monospaced(),
                    color = colors.primaryText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )

                Text(
                    text = "${attempt.elapsedMs} ms",
                    style = MaterialTheme.typography.labelSmall.monospaced(),
                    color = colors.tertiaryText,
                    maxLines = 1,
                )

                Icon(
                    imageVector = Icons.Rounded.KeyboardArrowDown,
                    contentDescription = if (isExpanded) "收起日志" else "展开日志",
                    tint = colors.tertiaryText,
                    modifier = Modifier
                        .size(16.dp)
                        .rotate(chevronRotation),
                )
            }

            if (attempt.httpStatus != null || attempt.code != null) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    attempt.httpStatus?.let { status ->
                        DiagnosticCodeChip(
                            text = if (status > 0) "HTTP $status" else "网络错误",
                            warning = status < 0 || status >= 400,
                        )
                    }
                    attempt.code?.let { code ->
                        DiagnosticCodeChip(
                            text = "code $code",
                            warning = code != 0,
                        )
                    }
                }
            }

            if (!isExpanded && trimmedMessage.isNotEmpty()) {
                Text(
                    text = trimmedMessage,
                    style = MaterialTheme.typography.labelSmall.monospaced(),
                    color = colors.secondaryText,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        AnimatedVisibility(
            visible = isExpanded,
            enter = expandVertically(
                animationSpec = spring(dampingRatio = 0.88f, stiffness = Spring.StiffnessMediumLow),
            ) + fadeIn(),
            exit = shrinkVertically(
                animationSpec = spring(dampingRatio = 0.88f, stiffness = Spring.StiffnessMediumLow),
            ) + fadeOut(),
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = 10.dp),
                    thickness = LiquidMetrics.hairlineWidth,
                    color = colors.hairline,
                )

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    if (trimmedMessage.isNotEmpty()) {
                        LabeledMonospaceBlock(
                            label = "响应摘要",
                            content = trimmedMessage,
                            contentColor = colors.primaryText,
                        )
                    }

                    if (trimmedUrl.isNotEmpty()) {
                        LabeledMonospaceBlock(
                            label = "请求 URL",
                            content = trimmedUrl,
                            contentColor = colors.secondaryText,
                        )
                    }

                    if (trimmedFinalUrl.isNotEmpty() && trimmedFinalUrl != trimmedUrl) {
                        LabeledMonospaceBlock(
                            label = "重定向终址",
                            content = trimmedFinalUrl,
                            contentColor = colors.secondaryText,
                        )
                    }

                    if (trimmedSnippet.isNotEmpty()) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(snippetShape)
                                .background(colors.subtleSurface)
                                .border(width = 0.5.dp, color = colors.hairline, shape = snippetShape)
                                .padding(8.dp),
                            verticalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            Text(
                                text = "响应片段",
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.tertiaryText,
                            )
                            SelectionContainer {
                                Text(
                                    text = trimmedSnippet,
                                    style = MaterialTheme.typography.labelSmall.monospaced(),
                                    color = colors.secondaryText,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LabeledMonospaceBlock(
    label: String,
    content: String,
    contentColor: Color,
) {
    val colors = LiquidTheme.colors
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = colors.tertiaryText,
        )
        SelectionContainer {
            Text(
                text = content,
                style = MaterialTheme.typography.labelSmall.monospaced(),
                color = contentColor,
            )
        }
    }
}

// ------------------------------------------------------------------ 共享徽章、标签与诊断芯片

@Composable
private fun HistoryKindBadge(entry: CheckInHistoryEntry) {
    val colors = LiquidTheme.colors
    val (title, fg, fill, border) = if (entry.dryRun) {
        BadgeStyle("演练", colors.accent, colors.accentFill, colors.accentBorder)
    } else {
        when (entry.ticketKind) {
            TicketKind.DYNAMIC_CHECKIN -> BadgeStyle(
                "动态码",
                colors.accent,
                colors.accentFill,
                colors.accentBorder,
            )
            TicketKind.LESSON_ONLY -> BadgeStyle(
                "课堂码",
                colors.secondaryText,
                colors.subtleSurface,
                colors.hairline,
            )
            TicketKind.LOGIN -> BadgeStyle(
                "登录码",
                colors.warning,
                colors.warningFill,
                colors.warningBorder,
            )
            TicketKind.UNKNOWN -> BadgeStyle(
                "其他",
                colors.secondaryText,
                colors.subtleSurface,
                colors.hairline,
            )
        }
    }

    Text(
        text = title,
        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
        color = fg,
        maxLines = 1,
        modifier = Modifier
            .clip(CircleShape)
            .background(fill)
            .border(width = 0.6.dp, color = border, shape = CircleShape)
            .padding(horizontal = 8.dp, vertical = 2.dp),
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FlowRowScope.HistoryOutcomeChips(entry: CheckInHistoryEntry) {
    val colors = LiquidTheme.colors
    val chipModifier = Modifier.align(Alignment.CenterVertically)
    if (entry.dryRun || (entry.dryRunCount > 0 && entry.succeededCount == 0 && entry.failedCount == 0)) {
        val count = if (entry.dryRunCount > 0) entry.dryRunCount else entry.totalCount
        OutcomeChip(
            text = "演练 $count",
            foreground = colors.accent,
            fill = colors.accentFill,
            border = colors.accentBorder,
            modifier = chipModifier,
        )
    } else {
        if (entry.succeededCount > 0) {
            OutcomeChip(
                text = "成功 ${entry.succeededCount}",
                foreground = colors.success,
                fill = colors.successFill,
                border = colors.successBorder,
                modifier = chipModifier,
            )
        }
        if (entry.failedCount > 0) {
            OutcomeChip(
                text = "失败 ${entry.failedCount}",
                foreground = colors.destructive,
                fill = colors.destructiveFill,
                border = colors.destructiveBorder,
                modifier = chipModifier,
            )
        }
        if (entry.dryRunCount > 0) {
            OutcomeChip(
                text = "演练 ${entry.dryRunCount}",
                foreground = colors.accent,
                fill = colors.accentFill,
                border = colors.accentBorder,
                modifier = chipModifier,
            )
        }
        if (entry.succeededCount == 0 && entry.failedCount == 0 && entry.dryRunCount == 0) {
            OutcomeChip(
                text = "共 ${entry.totalCount} 项",
                foreground = colors.secondaryText,
                fill = colors.subtleSurface,
                border = colors.hairline,
                modifier = chipModifier,
            )
        }
    }
}

@Composable
private fun OutcomeChip(
    text: String,
    foreground: Color,
    fill: Color,
    border: Color,
    modifier: Modifier = Modifier,
) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold).tabular(),
        color = foreground,
        maxLines = 1,
        modifier = modifier
            .clip(CircleShape)
            .background(fill)
            .border(width = 0.6.dp, color = border, shape = CircleShape)
            .padding(horizontal = 8.dp, vertical = 3.dp),
    )
}

@Composable
private fun StatusBadgePill(
    text: String,
    foreground: Color,
    fill: Color,
    border: Color,
) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
        color = foreground,
        maxLines = 1,
        modifier = Modifier
            .clip(CircleShape)
            .background(fill)
            .border(width = 0.6.dp, color = border, shape = CircleShape)
            .padding(horizontal = 7.dp, vertical = 2.dp),
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ResultDiagnosticChips(
    result: SignResult,
    useElevatedNeutralSurface: Boolean,
) {
    val strategy = result.strategyId?.trim()?.takeIf { it.isNotEmpty() }
    val httpStatus = result.effectiveHttpStatus
    val businessCode = result.effectiveBusinessCode
    if (httpStatus == null && businessCode == null && strategy == null) return

    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (httpStatus != null) {
            DiagnosticCodeChip(
                text = if (httpStatus > 0) "HTTP $httpStatus" else "网络错误",
                warning = httpStatus < 0 || httpStatus >= 400,
                useElevatedNeutralSurface = useElevatedNeutralSurface,
            )
        }
        if (businessCode != null) {
            DiagnosticCodeChip(
                text = "code $businessCode",
                warning = businessCode != 0,
                useElevatedNeutralSurface = useElevatedNeutralSurface,
            )
        }
        if (strategy != null) {
            DiagnosticCodeChip(
                text = strategy,
                warning = false,
                useElevatedNeutralSurface = useElevatedNeutralSurface,
            )
        }
    }
}

private data class BadgeStyle(
    val title: String,
    val foreground: Color,
    val fill: Color,
    val border: Color,
)

// ------------------------------------------------------------------ 语义色与工具函数

private fun SignState.statusIcon(): ImageVector = when (this) {
    SignState.SUCCESS -> Icons.Rounded.CheckCircle
    SignState.ALREADY -> Icons.Rounded.CheckCircleOutline
    SignState.DRY_RUN -> Icons.Rounded.Science
    SignState.AUTH_REQUIRED -> Icons.Rounded.PersonOff
    SignState.TICKET_EXPIRED -> Icons.Rounded.Schedule
    SignState.NO_CONTEXT -> Icons.AutoMirrored.Rounded.HelpOutline
    SignState.ERROR -> Icons.Rounded.WifiOff
    SignState.FAILED -> Icons.Rounded.Cancel
}

private fun currentStatusForegroundColor(state: SignState, colors: LiquidColors): Color = when {
    state.isSuccessLike -> colors.accent
    state.isFailureLike -> colors.warning
    else -> colors.secondaryText
}

private fun currentStatusFillColor(state: SignState, colors: LiquidColors): Color = when {
    state.isSuccessLike -> colors.accentFill
    state.isFailureLike -> colors.warningFill
    else -> colors.subtleSurface
}

private fun currentStatusBorderColor(state: SignState, colors: LiquidColors): Color = when {
    state.isSuccessLike -> colors.accentBorder
    state.isFailureLike -> colors.warningBorder
    else -> colors.hairline
}

private fun historyStatusForegroundColor(state: SignState, colors: LiquidColors): Color = when {
    state.isSuccessLike -> colors.success
    state.isFailureLike -> colors.destructive
    state.isDryRun -> colors.accent
    else -> colors.secondaryText
}

private fun historyStatusFillColor(state: SignState, colors: LiquidColors): Color = when {
    state.isSuccessLike -> colors.successFill
    state.isFailureLike -> colors.destructiveFill
    state.isDryRun -> colors.accentFill
    else -> colors.subtleSurface
}

private fun historyStatusBorderColor(state: SignState, colors: LiquidColors): Color = when {
    state.isSuccessLike -> colors.successBorder
    state.isFailureLike -> colors.destructiveBorder
    state.isDryRun -> colors.accentBorder
    else -> colors.hairline
}

private fun formatShortTimestamp(millis: Long): String =
    SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(Date(millis))

private fun formatFullTimestamp(millis: Long): String =
    SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(millis))

private fun copyTextToClipboard(context: Context, label: String, text: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
}
