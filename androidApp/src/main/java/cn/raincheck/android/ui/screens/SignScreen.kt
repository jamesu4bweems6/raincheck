package cn.raincheck.android.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.MenuBook
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.PersonOff
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.VpnKey
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cn.raincheck.android.ui.components.DiagnosticCodeChip
import cn.raincheck.android.ui.components.LiquidCapsulePill
import cn.raincheck.android.ui.components.LiquidElevatedCard
import cn.raincheck.android.ui.components.LiquidGlassCard
import cn.raincheck.android.ui.components.LiquidNoticeBox
import cn.raincheck.android.ui.components.LiquidPrimaryButton
import cn.raincheck.android.ui.components.LiquidSecondaryButton
import cn.raincheck.android.ui.components.LiquidSectionHeader
import cn.raincheck.android.ui.components.LiquidStatusChip
import cn.raincheck.android.ui.components.editionDisplayName
import cn.raincheck.android.ui.theme.LiquidMetrics
import cn.raincheck.android.ui.theme.LiquidTheme
import cn.raincheck.android.ui.theme.monospaced
import cn.raincheck.android.ui.theme.tabular
import cn.raincheck.android.viewmodel.RainCheckUiState
import cn.raincheck.android.viewmodel.RainCheckViewModel
import cn.raincheck.core.Account
import cn.raincheck.core.QrTicket
import cn.raincheck.core.SignResult
import cn.raincheck.core.SignState
import cn.raincheck.core.StrategyAttempt
import cn.raincheck.core.TicketKind
import kotlinx.coroutines.delay
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * 签到主界面（与 iOS `CheckInView.swift` 保持 100% 视觉与交互对齐）。
 */
@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun SignScreen(
    state: RainCheckUiState,
    vm: RainCheckViewModel,
    modifier: Modifier = Modifier,
) {
    val colors = LiquidTheme.colors
    val clipboardManager = LocalClipboardManager.current

    var overflowMenuExpanded by remember { mutableStateOf(false) }
    var showManualInputSheet by remember { mutableStateOf(false) }
    var manualInputText by remember { mutableStateOf("") }
    var showScheduleSheet by remember { mutableStateOf(false) }
    var expandedResultIds by remember { mutableStateOf<Set<String>>(emptySet()) }

    val enabledAccounts = state.enabledAccounts
    val selectedEnabledCount = state.selectedEnabledAccounts.size
    val allEnabledSelected = enabledAccounts.isNotEmpty() && selectedEnabledCount == enabledAccounts.size
    val canStartCheckIn = state.canStartCheckIn

    val latestSucceededCount = remember(state.results) {
        state.results.count { it.state.isSuccessLike }
    }
    val latestFailedResults = remember(state.results) {
        state.results.filter { it.state.isFailureLike }
    }
    val latestFailedCount = latestFailedResults.size
    val orderedLatestResults = remember(state.results) {
        state.results.filter { it.state.isFailureLike } + state.results.filterNot { it.state.isFailureLike }
    }
    val latestIsDryRunBatch = remember(state.results) {
        state.results.isNotEmpty() && state.results.all { it.state.isDryRun }
    }

    val handlePasteAction: () -> Unit = {
        val clip = clipboardManager.getText()?.text?.trim().orEmpty()
        if (clip.isNotEmpty()) {
            vm.applyQrInput(clip, autoStartCheckIn = true)
        } else {
            manualInputText = ""
            showManualInputSheet = true
        }
    }

    val copyBatchDiagnostics: () -> Unit = {
        val targets = latestFailedResults.ifEmpty { orderedLatestResults }
        if (targets.isNotEmpty()) {
            val report = targets.joinToString("\n\n---\n\n") { it.diagnosticReportText }
            clipboardManager.setText(AnnotatedString(report))
            vm.showToast("已复制失败原因与诊断信息")
        }
    }

    val copySingleDiagnostic: (SignResult) -> Unit = { result ->
        clipboardManager.setText(AnnotatedString(result.diagnosticReportText))
        vm.showToast("已复制失败原因与诊断信息")
    }

    LaunchedEffect(state.pendingOpenPasteAfterScanner) {
        if (state.pendingOpenPasteAfterScanner) {
            vm.consumePendingOpenPasteAfterScanner()
            handlePasteAction()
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
        verticalArrangement = Arrangement.spacedBy(LiquidMetrics.sectionSpacing),
    ) {
        item(key = "top-bar") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "签到",
                    style = MaterialTheme.typography.headlineLarge,
                    color = colors.primaryText,
                )

                Box {
                    IconButton(
                        onClick = { overflowMenuExpanded = true },
                        modifier = Modifier.semantics { contentDescription = "更多选项" },
                    ) {
                        Icon(
                            imageVector = if (state.dryRun) Icons.Rounded.Science else Icons.Rounded.MoreHoriz,
                            contentDescription = "更多选项",
                            tint = if (state.dryRun) colors.accent else colors.primaryText,
                        )
                    }

                    DropdownMenu(
                        expanded = overflowMenuExpanded,
                        onDismissRequest = { overflowMenuExpanded = false },
                        containerColor = colors.elevatedSurface,
                        shape = RoundedCornerShape(16.dp),
                        border = BorderStroke(LiquidMetrics.hairlineWidth, colors.hairline),
                    ) {
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = "演练模式",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = if (state.isCheckingIn) colors.tertiaryText else colors.primaryText,
                                )
                            },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Rounded.Science,
                                    contentDescription = null,
                                    tint = when {
                                        state.isCheckingIn -> colors.tertiaryText
                                        state.dryRun -> colors.accent
                                        else -> colors.secondaryText
                                    },
                                    modifier = Modifier.size(18.dp),
                                )
                            },
                            trailingIcon = if (state.dryRun) {
                                {
                                    Icon(
                                        imageVector = Icons.Rounded.Check,
                                        contentDescription = null,
                                        tint = colors.accent,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            } else {
                                null
                            },
                            enabled = !state.isCheckingIn,
                            onClick = {
                                overflowMenuExpanded = false
                                vm.setDryRun(!state.dryRun)
                            },
                        )

                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = "手动输入链接",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = if (state.isCheckingIn) colors.tertiaryText else colors.primaryText,
                                )
                            },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Rounded.Keyboard,
                                    contentDescription = null,
                                    tint = if (state.isCheckingIn) colors.tertiaryText else colors.secondaryText,
                                    modifier = Modifier.size(18.dp),
                                )
                            },
                            enabled = !state.isCheckingIn,
                            onClick = {
                                overflowMenuExpanded = false
                                manualInputText = ""
                                showManualInputSheet = true
                            },
                        )

                        if (state.currentTicket != null) {
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = "清除当前二维码",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = if (state.isCheckingIn) colors.tertiaryText else colors.primaryText,
                                    )
                                },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Rounded.Cancel,
                                        contentDescription = null,
                                        tint = if (state.isCheckingIn) colors.tertiaryText else colors.secondaryText,
                                        modifier = Modifier.size(18.dp),
                                    )
                                },
                                enabled = !state.isCheckingIn,
                                onClick = {
                                    overflowMenuExpanded = false
                                    vm.clearCurrentTicket()
                                },
                            )
                        }

                        HorizontalDivider(
                            modifier = Modifier.padding(vertical = 4.dp),
                            thickness = LiquidMetrics.hairlineWidth,
                            color = colors.hairline,
                        )

                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = "调度参数",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = if (state.isCheckingIn) colors.tertiaryText else colors.primaryText,
                                )
                            },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Rounded.Tune,
                                    contentDescription = null,
                                    tint = if (state.isCheckingIn) colors.tertiaryText else colors.secondaryText,
                                    modifier = Modifier.size(18.dp),
                                )
                            },
                            enabled = !state.isCheckingIn,
                            onClick = {
                                overflowMenuExpanded = false
                                showScheduleSheet = true
                            },
                        )
                    }
                }
            }
        }

        if (state.usedFallbackProfile) {
            item(key = "fallback-notice") {
                LiquidNoticeBox(
                    icon = Icons.Rounded.WarningAmber,
                    message = "协议配置文件解析异常，当前已自动切换为内置完整协议配置。",
                    tint = colors.warning,
                    textColor = colors.primaryText,
                    fillColor = colors.warningFill,
                    borderColor = colors.warningBorder,
                )
            }
        }

        if (state.storageError != null) {
            item(key = "storage-error") {
                StorageAlertBanner(
                    message = state.storageError,
                    onDismiss = vm::dismissStorageError,
                )
            }
        }

        if (state.dryRun) {
            item(key = "dry-run-banner") {
                DryRunBanner(
                    isCheckingIn = state.isCheckingIn,
                    onTurnOff = { vm.setDryRun(false) },
                )
            }
        }

        item(key = "account-selection") {
            AccountSelectionSection(
                enabledAccounts = enabledAccounts,
                selectedAccountIds = state.selectedAccountIds,
                selectedEnabledCount = selectedEnabledCount,
                allEnabledSelected = allEnabledSelected,
                isCheckingIn = state.isCheckingIn,
                onToggleSelectAll = vm::toggleSelectAllEnabled,
                onToggleAccount = vm::toggleAccountSelection,
            )
        }

        item(key = "scan-hero") {
            ScanHeroCard(
                dryRun = state.dryRun,
                selectedEnabledCount = selectedEnabledCount,
                isCheckingIn = state.isCheckingIn,
                onOpenScanner = vm::openScanner,
                onPasteLink = handlePasteAction,
            )
        }

        if (state.isCheckingIn) {
            item(key = "progress-card") {
                CheckInProgressCard(
                    dryRun = state.dryRun,
                    completedCount = state.checkInCompletedCount,
                    totalCount = state.checkInTotalCount,
                    onCancel = vm::cancelCheckIn,
                )
            }
        }

        val currentTicket = state.currentTicket
        if (currentTicket != null) {
            val showSummary = !state.isCheckingIn &&
                state.results.isNotEmpty() &&
                state.lastBatchTicket?.raw == currentTicket.raw

            item(key = "ticket-summary") {
                TicketSummaryCard(
                    ticket = currentTicket,
                    isTrustedHost = vm.isTicketHostTrusted(currentTicket),
                    isCheckingIn = state.isCheckingIn,
                    showResultSummary = showSummary,
                    orderedResults = orderedLatestResults,
                    succeededCount = latestSucceededCount,
                    failedCount = latestFailedCount,
                    totalResultCount = state.results.size,
                    isDryRunBatch = latestIsDryRunBatch,
                    expandedResultIds = expandedResultIds,
                    onClearTicket = vm::clearCurrentTicket,
                    onRetryFailed = vm::retryFailed,
                    onCopyBatchDiagnostics = copyBatchDiagnostics,
                    onCopySingleDiagnostic = copySingleDiagnostic,
                    onToggleExpandResult = { resultId ->
                        expandedResultIds = if (resultId in expandedResultIds) {
                            expandedResultIds - resultId
                        } else {
                            expandedResultIds + resultId
                        }
                    },
                )
            }

            if (!state.isCheckingIn && canStartCheckIn) {
                item(key = "manual-rerun") {
                    LiquidSecondaryButton(
                        text = if (state.dryRun) "重新执行演练" else "重新为已选账号签到",
                        icon = if (state.dryRun) Icons.Rounded.Science else Icons.Rounded.Refresh,
                        fullWidth = true,
                        onClick = vm::startCheckIn,
                    )
                }
            }
        }
    }

    if (showManualInputSheet) {
        ManualLinkInputSheet(
            text = manualInputText,
            onTextChange = { manualInputText = it },
            selectedAccountCount = selectedEnabledCount,
            isDryRun = state.dryRun,
            onDismiss = { showManualInputSheet = false },
            onConfirm = { trimmed ->
                showManualInputSheet = false
                vm.applyQrInput(trimmed, autoStartCheckIn = true)
            },
            onPasteFromClipboard = {
                clipboardManager.getText()?.text?.trim()?.let { pasted ->
                    manualInputText = pasted
                }
            },
        )
    }

    if (showScheduleSheet) {
        ScheduleSettingsSheet(
            concurrency = state.concurrency,
            staggerMs = state.staggerMs,
            retryCount = state.retryCount,
            isCheckingIn = state.isCheckingIn,
            onUpdate = { concurrency, staggerMs, retryCount ->
                vm.updateScheduleSettings(
                    concurrency = concurrency,
                    staggerMs = staggerMs,
                    retryCount = retryCount,
                )
            },
            onDismiss = { showScheduleSheet = false },
        )
    }
}

@Composable
private fun StorageAlertBanner(
    message: String,
    onDismiss: () -> Unit,
) {
    val colors = LiquidTheme.colors
    LiquidElevatedCard(
        modifier = Modifier.fillMaxWidth(),
        cornerRadius = LiquidMetrics.cornerRadiusBanner,
        borderColor = colors.destructiveBorder,
        borderWidth = LiquidMetrics.hairlineWidth,
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.ErrorOutline,
                contentDescription = null,
                tint = colors.destructive,
                modifier = Modifier.size(18.dp),
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = "加密账号库提醒",
                    style = MaterialTheme.typography.titleSmall.copy(fontSize = 14.sp),
                    color = colors.primaryText,
                )
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.secondaryText,
                )
            }
            LiquidCapsulePill(
                text = "知道了",
                foregroundColor = colors.primaryText,
                fillColor = colors.subtleSurface,
                borderColor = colors.hairline,
                minHeight = 30.dp,
                horizontalPadding = 12.dp,
                verticalPadding = 5.dp,
                onClick = onDismiss,
            )
        }
    }
}

@Composable
private fun DryRunBanner(
    isCheckingIn: Boolean,
    onTurnOff: () -> Unit,
) {
    val colors = LiquidTheme.colors
    val shape = RoundedCornerShape(LiquidMetrics.cornerRadiusBanner)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(colors.elevatedSurface)
            .border(width = LiquidMetrics.hairlineWidth, color = colors.hairline, shape = shape)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            modifier = Modifier.weight(1f),
            contentAlignment = Alignment.CenterStart,
        ) {
            LiquidStatusChip(
                text = "演练模式 · 不发送网络请求",
                icon = Icons.Rounded.Science,
                emphasized = true,
            )
        }
        LiquidCapsulePill(
            text = "关闭",
            foregroundColor = colors.primaryText,
            fillColor = colors.subtleSurface,
            borderColor = colors.hairline,
            minWidth = 68.dp,
            minHeight = 32.dp,
            horizontalPadding = 14.dp,
            verticalPadding = 7.dp,
            enabled = !isCheckingIn,
            onClick = onTurnOff,
        )
    }
}

@Composable
private fun AccountSelectionSection(
    enabledAccounts: List<Account>,
    selectedAccountIds: Set<String>,
    selectedEnabledCount: Int,
    allEnabledSelected: Boolean,
    isCheckingIn: Boolean,
    onToggleSelectAll: () -> Unit,
    onToggleAccount: (String) -> Unit,
) {
    val colors = LiquidTheme.colors

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            LiquidSectionHeader(
                title = "1. 选择签到账号",
                trailing = "已选 $selectedEnabledCount / ${enabledAccounts.size}",
                modifier = Modifier.weight(1f),
            )

            if (enabledAccounts.isNotEmpty()) {
                LiquidCapsulePill(
                    text = if (allEnabledSelected) "取消全选" else "全选",
                    foregroundColor = colors.accent,
                    fillColor = colors.accentFill,
                    borderColor = colors.accentBorder,
                    minWidth = 72.dp,
                    minHeight = 30.dp,
                    horizontalPadding = 14.dp,
                    verticalPadding = 6.dp,
                    enabled = !isCheckingIn,
                    onClick = onToggleSelectAll,
                )
            }
        }

        if (enabledAccounts.isEmpty()) {
            LiquidElevatedCard(
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(
                    horizontal = LiquidMetrics.cardPadding,
                    vertical = 26.dp,
                ),
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.PersonOff,
                        contentDescription = null,
                        tint = colors.secondaryText,
                        modifier = Modifier.size(28.dp),
                    )
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = "暂无已启用账号",
                            style = MaterialTheme.typography.titleSmall,
                            color = colors.primaryText,
                        )
                        Text(
                            text = "请前往「账号」页面添加或启用账号。",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.secondaryText,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
        } else {
            LiquidElevatedCard(modifier = Modifier.fillMaxWidth()) {
                enabledAccounts.forEachIndexed { index, account ->
                    val isSelected = account.id in selectedAccountIds
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(if (isSelected) colors.accentRowTint else Color.Transparent)
                            .alpha(if (isCheckingIn) 0.65f else 1f)
                            .clickable(
                                enabled = !isCheckingIn,
                                role = Role.Checkbox,
                                onClick = { onToggleAccount(account.id) },
                            )
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Icon(
                            imageVector = if (isSelected) {
                                Icons.Rounded.CheckCircle
                            } else {
                                Icons.Rounded.RadioButtonUnchecked
                            },
                            contentDescription = if (isSelected) "已选择" else "未选择",
                            tint = if (isSelected) colors.accent else colors.secondaryText,
                            modifier = Modifier.size(22.dp),
                        )

                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            Text(
                                text = account.label,
                                style = MaterialTheme.typography.titleSmall,
                                color = colors.primaryText,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = "${editionDisplayName(account.host)} · ${account.authKindLabel}",
                                style = MaterialTheme.typography.labelMedium,
                                color = colors.secondaryText,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }

                        if (!account.hasCredential) {
                            Text(
                                text = "缺少凭据",
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.secondaryText,
                                maxLines = 1,
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(colors.subtleSurface)
                                    .padding(horizontal = 8.dp, vertical = 3.dp),
                            )
                        }
                    }

                    if (index < enabledAccounts.lastIndex) {
                        HorizontalDivider(
                            modifier = Modifier.padding(start = 48.dp),
                            thickness = LiquidMetrics.hairlineWidth,
                            color = colors.hairline,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ScanHeroCard(
    dryRun: Boolean,
    selectedEnabledCount: Int,
    isCheckingIn: Boolean,
    onOpenScanner: () -> Unit,
    onPasteLink: () -> Unit,
) {
    val colors = LiquidTheme.colors
    val subtitle = when {
        selectedEnabledCount > 0 && dryRun ->
            "支持动态签到码，扫码后留在扫码页持续识别演练已选的 $selectedEnabledCount 个账号。"
        selectedEnabledCount > 0 ->
            "支持动态签到码，扫码后留在扫码页持续识别，已成功账号本轮自动跳过不再重复提交。"
        else ->
            "请先在上方勾选至少一个要签到的账号（支持多选），扫码后将留在扫码页持续识别并自动跳过已成功账号。"
    }

    LiquidGlassCard(modifier = Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                val iconShape = RoundedCornerShape(12.dp)
                Box(
                    modifier = Modifier
                        .size(42.dp)
                        .clip(iconShape)
                        .background(colors.accentFill)
                        .border(width = LiquidMetrics.hairlineWidth, color = colors.accentBorder, shape = iconShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.QrCodeScanner,
                        contentDescription = null,
                        tint = colors.accent,
                        modifier = Modifier.size(20.dp),
                    )
                }

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = if (dryRun) "2. 扫码自动演练" else "2. 扫码自动签到",
                        style = MaterialTheme.typography.titleMedium,
                        color = colors.primaryText,
                    )
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.secondaryText,
                    )
                }
            }

            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    LiquidPrimaryButton(
                        text = if (dryRun) "扫码自动演练" else "扫码自动签到",
                        icon = Icons.Rounded.QrCodeScanner,
                        enabled = selectedEnabledCount > 0 && !isCheckingIn,
                        fullWidth = true,
                        horizontalPadding = 14.dp,
                        onClick = onOpenScanner,
                        modifier = Modifier.weight(1f),
                    )

                    LiquidSecondaryButton(
                        text = "粘贴链接",
                        icon = Icons.Rounded.ContentPaste,
                        enabled = !isCheckingIn,
                        fullWidth = true,
                        horizontalPadding = 14.dp,
                        onClick = onPasteLink,
                        modifier = Modifier.weight(1f),
                    )
                }

                if (selectedEnabledCount == 0 && !isCheckingIn) {
                    Text(
                        text = "请先在上方选择至少一个已启用账号",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.secondaryText,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}

@Composable
private fun CheckInProgressCard(
    dryRun: Boolean,
    completedCount: Int,
    totalCount: Int,
    onCancel: () -> Unit,
) {
    val colors = LiquidTheme.colors
    val safeTotal = max(totalCount, 1)
    val clampedCompleted = completedCount.coerceIn(0, safeTotal)
    val progress = clampedCompleted.toFloat() / safeTotal.toFloat()

    LiquidGlassCard(modifier = Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(22.dp),
                    strokeWidth = 2.5.dp,
                    color = colors.accent,
                )

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = if (dryRun) "正在执行模拟演练" else "正在自动签到",
                        style = MaterialTheme.typography.titleSmall,
                        color = colors.primaryText,
                    )
                    Text(
                        text = "进度 $completedCount / $safeTotal",
                        style = MaterialTheme.typography.labelMedium.monospaced(),
                        color = colors.secondaryText,
                    )
                }

                LiquidSecondaryButton(
                    text = "取消",
                    minWidth = 88.dp,
                    horizontalPadding = LiquidMetrics.buttonCompactHorizontalPadding,
                    onClick = onCancel,
                )
            }

            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(5.dp)
                    .clip(CircleShape),
                color = colors.accent,
                trackColor = colors.subtleSurface,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TicketSummaryCard(
    ticket: QrTicket,
    isTrustedHost: Boolean,
    isCheckingIn: Boolean,
    showResultSummary: Boolean,
    orderedResults: List<SignResult>,
    succeededCount: Int,
    failedCount: Int,
    totalResultCount: Int,
    isDryRunBatch: Boolean,
    expandedResultIds: Set<String>,
    onClearTicket: () -> Unit,
    onRetryFailed: () -> Unit,
    onCopyBatchDiagnostics: () -> Unit,
    onCopySingleDiagnostic: (SignResult) -> Unit,
    onToggleExpandResult: (String) -> Unit,
) {
    val colors = LiquidTheme.colors

    LiquidGlassCard(modifier = Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                LiquidStatusChip(
                    text = ticket.kind.displayTitle,
                    icon = ticketIcon(ticket.kind),
                    emphasized = ticket.kind == TicketKind.DYNAMIC_CHECKIN,
                )

                Spacer(modifier = Modifier.weight(1f))

                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .alpha(if (isCheckingIn) 0.45f else 1f)
                        .clip(CircleShape)
                        .background(colors.subtleSurface)
                        .border(width = LiquidMetrics.hairlineWidth, color = colors.hairline, shape = CircleShape)
                        .clickable(
                            enabled = !isCheckingIn,
                            role = Role.Button,
                            onClick = onClearTicket,
                        )
                        .semantics { contentDescription = "清除当前二维码" },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "清除当前二维码",
                        tint = colors.secondaryText,
                        modifier = Modifier.size(15.dp),
                    )
                }
            }

            if (ticket.kind == TicketKind.DYNAMIC_CHECKIN) {
                val issuedAt = ticket.issuedAtEpochSeconds
                if (issuedAt != null) {
                    DynamicCountdownStrip(issuedAtEpochSeconds = issuedAt)
                } else {
                    DynamicFreshnessHintStrip()
                }
            }

            HorizontalDivider(
                thickness = LiquidMetrics.hairlineWidth,
                color = colors.hairline,
            )

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val host = ticket.host?.trim()
                if (!host.isNullOrEmpty()) {
                    TicketMetaRow(
                        label = "平台",
                        value = "${editionDisplayName(host)} · $host",
                    )
                }

                val lessonId = ticket.lessonId?.trim()
                if (!lessonId.isNullOrEmpty()) {
                    TicketMetaRow(
                        label = "课堂 ID",
                        value = lessonId,
                        monospaced = true,
                    )
                } else {
                    Text(
                        text = ticket.summary(),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.secondaryText,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                val checkinId = ticket.checkinId?.trim()
                if (!checkinId.isNullOrEmpty()) {
                    TicketMetaRow(
                        label = "签到 ID",
                        value = checkinId,
                        monospaced = true,
                    )
                }
            }

            if (ticket.kind == TicketKind.LOGIN) {
                LiquidNoticeBox(
                    icon = Icons.Rounded.Info,
                    message = "这是登录二维码而非课堂签到码；如需添加账号，请前往「账号」页使用手机号验证码登录或手动导入。",
                )
            }

            if (!isTrustedHost) {
                LiquidNoticeBox(
                    icon = Icons.Rounded.WarningAmber,
                    message = "目标域名不在受信任白名单内，已暂停自动签到，请核对二维码来源后再手动执行。",
                )
            }

            if (showResultSummary) {
                LatestResultSummaryStrip(
                    orderedResults = orderedResults,
                    succeededCount = succeededCount,
                    failedCount = failedCount,
                    totalResultCount = totalResultCount,
                    isDryRunBatch = isDryRunBatch,
                    expandedResultIds = expandedResultIds,
                    onRetryFailed = onRetryFailed,
                    onCopyBatchDiagnostics = onCopyBatchDiagnostics,
                    onCopySingleDiagnostic = onCopySingleDiagnostic,
                    onToggleExpandResult = onToggleExpandResult,
                )
            }
        }
    }
}

@Composable
private fun DynamicCountdownStrip(issuedAtEpochSeconds: Double) {
    val colors = LiquidTheme.colors
    var nowEpochSeconds by remember(issuedAtEpochSeconds) {
        mutableDoubleStateOf(System.currentTimeMillis() / 1000.0)
    }

    LaunchedEffect(issuedAtEpochSeconds) {
        while (true) {
            nowEpochSeconds = System.currentTimeMillis() / 1000.0
            delay(1_000L)
        }
    }

    val elapsed = max(0, (nowEpochSeconds - issuedAtEpochSeconds).toInt())
    val isWarning = elapsed >= 8
    val elapsedLabel = if (elapsed < 600) "${elapsed}s" else "${elapsed / 60} 分钟"
    val labelText = "动态码已过去 $elapsedLabel（通常 8–15 秒刷新）"
    val shape = RoundedCornerShape(12.dp)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(if (isWarning) colors.warningFill else colors.subtleSurface)
            .border(
                width = LiquidMetrics.hairlineWidth,
                color = if (isWarning) colors.warningBorder else colors.hairline,
                shape = shape,
            )
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = if (isWarning) Icons.Rounded.Timer else Icons.Rounded.Schedule,
            contentDescription = null,
            tint = if (isWarning) colors.warning else colors.secondaryText,
            modifier = Modifier.size(15.dp),
        )
        Text(
            text = labelText,
            style = MaterialTheme.typography.labelMedium.copy(
                fontWeight = if (isWarning) FontWeight.SemiBold else FontWeight.Medium,
            ).tabular(),
            color = if (isWarning) colors.warning else colors.secondaryText,
        )
    }
}

@Composable
private fun DynamicFreshnessHintStrip() {
    val colors = LiquidTheme.colors
    val shape = RoundedCornerShape(12.dp)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(colors.subtleSurface)
            .border(width = LiquidMetrics.hairlineWidth, color = colors.hairline, shape = shape)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = Icons.Rounded.Schedule,
            contentDescription = null,
            tint = colors.secondaryText,
            modifier = Modifier.size(15.dp),
        )
        Text(
            text = "动态签到码通常 8–15 秒刷新，请尽快完成签到",
            style = MaterialTheme.typography.labelMedium,
            color = colors.secondaryText,
        )
    }
}

@Composable
private fun TicketMetaRow(
    label: String,
    value: String,
    monospaced: Boolean = false,
) {
    val colors = LiquidTheme.colors
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = colors.tertiaryText,
            modifier = Modifier.width(52.dp),
        )
        Text(
            text = value,
            style = if (monospaced) MaterialTheme.typography.bodyMedium.monospaced() else MaterialTheme.typography.bodyMedium,
            color = colors.primaryText,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LatestResultSummaryStrip(
    orderedResults: List<SignResult>,
    succeededCount: Int,
    failedCount: Int,
    totalResultCount: Int,
    isDryRunBatch: Boolean,
    expandedResultIds: Set<String>,
    onRetryFailed: () -> Unit,
    onCopyBatchDiagnostics: () -> Unit,
    onCopySingleDiagnostic: (SignResult) -> Unit,
    onToggleExpandResult: (String) -> Unit,
) {
    val colors = LiquidTheme.colors
    val headerShape = RoundedCornerShape(LiquidMetrics.cornerRadiusControl)
    val hasFailures = failedCount > 0 && !isDryRunBatch

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(headerShape)
                .background(colors.subtleSurface)
                .border(
                    width = LiquidMetrics.hairlineWidth,
                    color = if (hasFailures) colors.warningBorder else colors.hairline,
                    shape = headerShape,
                )
                .padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            when {
                isDryRunBatch -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Science,
                            contentDescription = null,
                            tint = colors.accent,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = "演练完成 · 已模拟 $totalResultCount 个账号",
                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold).tabular(),
                            color = colors.primaryText,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        CopyDiagnosticsCapsule(onClick = onCopyBatchDiagnostics)
                    }
                }

                failedCount > 0 -> {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.WarningAmber,
                                contentDescription = null,
                                tint = colors.warning,
                                modifier = Modifier.size(16.dp),
                            )
                            Text(
                                text = "成功 $succeededCount · 失败 $failedCount",
                                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold).tabular(),
                                color = colors.primaryText,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = "共 $totalResultCount 个账号",
                                style = MaterialTheme.typography.labelSmall.tabular(),
                                color = colors.tertiaryText,
                                maxLines = 1,
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            LiquidCapsulePill(
                                text = "重试失败项",
                                icon = Icons.Rounded.Refresh,
                                foregroundColor = colors.accent,
                                fillColor = colors.accentFill,
                                borderColor = colors.accentBorder,
                                minHeight = 34.dp,
                                horizontalPadding = 14.dp,
                                verticalPadding = 7.dp,
                                onClick = onRetryFailed,
                                modifier = Modifier.weight(1f),
                            )
                            CopyDiagnosticsCapsule(onClick = onCopyBatchDiagnostics)
                        }
                    }
                }

                else -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.CheckCircle,
                            contentDescription = null,
                            tint = colors.accent,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = "成功 $succeededCount · 失败 $failedCount",
                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold).tabular(),
                            color = colors.primaryText,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        CopyDiagnosticsCapsule(onClick = onCopyBatchDiagnostics)
                    }
                }
            }
        }

        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            orderedResults.forEach { result ->
                LatestResultRow(
                    result = result,
                    isExpanded = result.id in expandedResultIds,
                    onToggleExpand = { onToggleExpandResult(result.id) },
                    onCopySingle = { onCopySingleDiagnostic(result) },
                )
            }
        }
    }
}

@Composable
private fun CopyDiagnosticsCapsule(onClick: () -> Unit) {
    val colors = LiquidTheme.colors
    LiquidCapsulePill(
        text = "复制诊断",
        icon = Icons.Rounded.ContentCopy,
        foregroundColor = colors.primaryText,
        fillColor = colors.elevatedSurface,
        borderColor = colors.hairline,
        minWidth = 88.dp,
        minHeight = 34.dp,
        horizontalPadding = 12.dp,
        verticalPadding = 7.dp,
        onClick = onClick,
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LatestResultRow(
    result: SignResult,
    isExpanded: Boolean,
    onToggleExpand: () -> Unit,
    onCopySingle: () -> Unit,
) {
    val colors = LiquidTheme.colors
    val isFailure = result.state.isFailureLike
    val statusFg = when {
        result.state.isSuccessLike -> colors.accent
        isFailure -> colors.warning
        else -> colors.secondaryText
    }
    val statusFill = when {
        result.state.isSuccessLike -> colors.accentFill
        isFailure -> colors.warningFill
        else -> colors.elevatedSurface
    }
    val statusBorder = when {
        result.state.isSuccessLike -> colors.accentBorder
        isFailure -> colors.warningBorder
        else -> colors.hairline
    }
    val rowShape = RoundedCornerShape(LiquidMetrics.cornerRadiusControl)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(rowShape)
            .background(colors.subtleSurface)
            .border(
                width = LiquidMetrics.hairlineWidth,
                color = if (isFailure) colors.warningBorder else colors.hairline,
                shape = rowShape,
            )
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = signStateIcon(result.state),
                        contentDescription = null,
                        tint = statusFg,
                        modifier = Modifier.size(15.dp),
                    )
                    Text(
                        text = result.accountLabel,
                        style = MaterialTheme.typography.titleSmall,
                        color = colors.primaryText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                if (result.host.isNotBlank()) {
                    Text(
                        text = "${editionDisplayName(result.host)} · ${result.host}",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.tertiaryText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Text(
                text = result.state.displayTitle,
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                color = statusFg,
                maxLines = 1,
                modifier = Modifier
                    .clip(CircleShape)
                    .background(statusFill)
                    .border(width = LiquidMetrics.hairlineWidth, color = statusBorder, shape = CircleShape)
                    .padding(horizontal = 9.dp, vertical = 4.dp),
            )
        }

        SelectionContainer {
            Text(
                text = result.diagnosticReason,
                style = if (isFailure) MaterialTheme.typography.bodySmall else MaterialTheme.typography.labelMedium,
                color = if (isFailure) colors.primaryText else colors.secondaryText,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        ResultMetaChips(result = result)

        if (result.attempts.isNotEmpty() || isFailure) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (result.attempts.isNotEmpty()) {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(role = Role.Button, onClick = onToggleExpand)
                            .padding(vertical = 3.dp, horizontal = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            imageVector = if (isExpanded) {
                                Icons.Rounded.KeyboardArrowUp
                            } else {
                                Icons.Rounded.KeyboardArrowDown
                            },
                            contentDescription = null,
                            tint = colors.accent,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = if (isExpanded) "收起请求链路" else "查看请求链路（${result.attempts.size}）",
                            style = MaterialTheme.typography.labelMedium.tabular(),
                            color = colors.accent,
                        )
                    }
                }

                Spacer(modifier = Modifier.weight(1f))

                if (isFailure) {
                    LiquidCapsulePill(
                        text = "复制",
                        icon = Icons.Rounded.ContentCopy,
                        foregroundColor = colors.secondaryText,
                        fillColor = colors.elevatedSurface,
                        borderColor = colors.hairline,
                        borderWidth = 0.6.dp,
                        minHeight = 26.dp,
                        horizontalPadding = 9.dp,
                        verticalPadding = 4.dp,
                        onClick = onCopySingle,
                    )
                }
            }
        }

        AnimatedVisibility(
            visible = isExpanded && result.attempts.isNotEmpty(),
            enter = fadeIn() + expandVertically(),
            exit = fadeOut() + shrinkVertically(),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                HorizontalDivider(
                    thickness = LiquidMetrics.hairlineWidth,
                    color = colors.hairline,
                )
                Spacer(modifier = Modifier.height(2.dp))
                result.attempts.forEachIndexed { index, attempt ->
                    LatestAttemptCard(attempt = attempt, index = index)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ResultMetaChips(result: SignResult) {
    val colors = LiquidTheme.colors
    val strategy = result.strategyId?.trim()?.takeIf { it.isNotEmpty() }
    val httpStatus = result.effectiveHttpStatus
    val businessCode = result.effectiveBusinessCode
    val hasPrimaryChips = httpStatus != null || businessCode != null || result.elapsedMs > 0L

    if (!hasPrimaryChips && strategy == null) return

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (hasPrimaryChips) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (httpStatus != null) {
                    DiagnosticCodeChip(
                        text = if (httpStatus > 0) "HTTP $httpStatus" else "网络错误",
                        warning = httpStatus < 0 || httpStatus >= 400,
                        useElevatedNeutralSurface = true,
                    )
                }
                if (businessCode != null) {
                    DiagnosticCodeChip(
                        text = "code $businessCode",
                        warning = businessCode != 0,
                        useElevatedNeutralSurface = true,
                    )
                }
                if (result.elapsedMs > 0L) {
                    DiagnosticCodeChip(
                        text = "${result.elapsedMs} ms",
                        warning = false,
                        useElevatedNeutralSurface = true,
                    )
                }
            }
        }

        if (strategy != null) {
            Text(
                text = "策略：$strategy",
                style = MaterialTheme.typography.labelSmall.monospaced(),
                color = colors.tertiaryText,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LatestAttemptCard(
    attempt: StrategyAttempt,
    index: Int,
) {
    val colors = LiquidTheme.colors
    val trimmedMessage = attempt.message?.trim().orEmpty()
    val trimmedUrl = attempt.effectiveUrl.trim()
    val trimmedFinalUrl = attempt.finalUrl?.trim()?.takeIf { it.isNotEmpty() && it != trimmedUrl }
    val trimmedSnippet = attempt.rawSnippet?.trim()?.takeIf { it.isNotEmpty() && it != trimmedMessage }
    val cardShape = RoundedCornerShape(10.dp)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(cardShape)
            .background(colors.elevatedSurface)
            .border(width = 0.5.dp, color = colors.hairline, shape = cardShape)
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            val headerTitle = if (attempt.effectiveMethod.isNotEmpty()) {
                "#${index + 1} ${attempt.strategy} · ${attempt.effectiveMethod}"
            } else {
                "#${index + 1} ${attempt.strategy}"
            }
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
                attempt.code?.let { bizCode ->
                    DiagnosticCodeChip(
                        text = "code $bizCode",
                        warning = bizCode != 0,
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

        if (trimmedFinalUrl != null) {
            Text(
                text = "重定向 → $trimmedFinalUrl",
                style = MaterialTheme.typography.labelSmall.monospaced(),
                color = colors.secondaryText,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }

        if (trimmedSnippet != null) {
            val snippetShape = RoundedCornerShape(LiquidMetrics.cornerRadiusSnippet)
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ManualLinkInputSheet(
    text: String,
    onTextChange: (String) -> Unit,
    selectedAccountCount: Int,
    isDryRun: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
    onPasteFromClipboard: () -> Unit,
) {
    val colors = LiquidTheme.colors
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val trimmed = text.trim()

    val descriptionText = when {
        selectedAccountCount > 0 && isDryRun ->
            "输入或粘贴雨课堂签到链接，确认后将为已选的 $selectedAccountCount 个账号自动执行演练。"
        selectedAccountCount > 0 ->
            "输入或粘贴雨课堂签到链接，确认后将为已选的 $selectedAccountCount 个账号自动签到。"
        else ->
            "输入或粘贴雨课堂签到链接。当前尚未选择账号，识别后请先在签到页勾选要签到的账号。"
    }

    val confirmButtonTitle = when {
        selectedAccountCount == 0 -> "识别链接"
        isDryRun -> "识别并自动演练"
        else -> "识别并自动签到"
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = colors.canvasBackground,
        contentColor = colors.primaryText,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(
                    start = LiquidMetrics.pageHorizontalPadding,
                    end = LiquidMetrics.pageHorizontalPadding,
                    bottom = LiquidMetrics.sheetScrollBottomPadding,
                ),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                TextButton(onClick = onDismiss) {
                    Text(
                        text = "取消",
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.secondaryText,
                    )
                }

                Text(
                    text = "输入链接",
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.primaryText,
                )

                TextButton(
                    onClick = { if (trimmed.isNotEmpty()) onConfirm(trimmed) },
                    enabled = trimmed.isNotEmpty(),
                ) {
                    Text(
                        text = "确认",
                        style = MaterialTheme.typography.labelLarge,
                        color = if (trimmed.isNotEmpty()) colors.accent else colors.tertiaryText,
                    )
                }
            }

            Text(
                text = descriptionText,
                style = MaterialTheme.typography.bodyMedium,
                color = colors.secondaryText,
            )

            OutlinedTextField(
                value = text,
                onValueChange = onTextChange,
                placeholder = {
                    Text(
                        text = "粘贴或输入二维码内容",
                        style = MaterialTheme.typography.bodyMedium.monospaced(),
                        color = colors.tertiaryText,
                    )
                },
                textStyle = MaterialTheme.typography.bodyMedium.monospaced().copy(color = colors.primaryText),
                minLines = 3,
                maxLines = 6,
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.None,
                    autoCorrectEnabled = false,
                ),
                shape = RoundedCornerShape(LiquidMetrics.cornerRadiusControl),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = colors.elevatedSurface,
                    unfocusedContainerColor = colors.elevatedSurface,
                    focusedBorderColor = colors.accent.copy(alpha = 0.65f),
                    unfocusedBorderColor = colors.hairline,
                    cursorColor = colors.accent,
                ),
                modifier = Modifier.fillMaxWidth(),
            )

            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                LiquidPrimaryButton(
                    text = confirmButtonTitle,
                    icon = Icons.Rounded.QrCodeScanner,
                    enabled = trimmed.isNotEmpty(),
                    fullWidth = true,
                    onClick = { onConfirm(trimmed) },
                )

                LiquidSecondaryButton(
                    text = "从剪贴板粘贴",
                    icon = Icons.Rounded.ContentPaste,
                    fullWidth = true,
                    onClick = onPasteFromClipboard,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun ScheduleSettingsSheet(
    concurrency: Int,
    staggerMs: Long,
    retryCount: Int,
    isCheckingIn: Boolean,
    onUpdate: (concurrency: Int, staggerMs: Long, retryCount: Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = LiquidTheme.colors
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val staggerOptions = remember { listOf(0L, 60L, 120L, 250L, 500L) }
    val retryOptions = remember { listOf(1, 2, 3, 4, 5) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = colors.canvasBackground,
        contentColor = colors.primaryText,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(
                    start = LiquidMetrics.pageHorizontalPadding,
                    end = LiquidMetrics.pageHorizontalPadding,
                    bottom = LiquidMetrics.sheetScrollBottomPadding,
                ),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Spacer(modifier = Modifier.width(48.dp))
                Text(
                    text = "调度参数",
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.primaryText,
                )
                TextButton(onClick = onDismiss) {
                    Text(
                        text = "完成",
                        style = MaterialTheme.typography.labelLarge,
                        color = colors.accent,
                    )
                }
            }

            LiquidGlassCard(modifier = Modifier.fillMaxWidth()) {
                Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = "并发协程数",
                                style = MaterialTheme.typography.titleSmall,
                                color = colors.primaryText,
                            )
                            LiquidStatusChip(
                                text = "$concurrency 并发",
                                emphasized = true,
                            )
                        }
                        Slider(
                            value = concurrency.toFloat(),
                            onValueChange = { v ->
                                onUpdate(v.roundToInt().coerceIn(1, 32), staggerMs, retryCount)
                            },
                            valueRange = 1f..32f,
                            steps = 30,
                            enabled = !isCheckingIn,
                            colors = SliderDefaults.colors(
                                thumbColor = colors.accent,
                                activeTrackColor = colors.accent,
                                inactiveTrackColor = colors.subtleSurface,
                            ),
                        )
                    }

                    HorizontalDivider(
                        thickness = LiquidMetrics.hairlineWidth,
                        color = colors.hairline,
                    )

                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "账号错开延迟",
                            style = MaterialTheme.typography.titleSmall,
                            color = colors.primaryText,
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            staggerOptions.forEach { ms ->
                                val selected = staggerMs == ms
                                LiquidCapsulePill(
                                    text = if (ms == 0L) "无延迟" else "${ms} ms",
                                    foregroundColor = if (selected) colors.accent else colors.secondaryText,
                                    fillColor = if (selected) colors.accentFill else colors.subtleSurface,
                                    borderColor = if (selected) colors.accentBorder else colors.hairline,
                                    enabled = !isCheckingIn,
                                    onClick = { onUpdate(concurrency, ms, retryCount) },
                                )
                            }
                        }
                    }

                    HorizontalDivider(
                        thickness = LiquidMetrics.hairlineWidth,
                        color = colors.hairline,
                    )

                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "单策略最大尝试次数",
                            style = MaterialTheme.typography.titleSmall,
                            color = colors.primaryText,
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            retryOptions.forEach { count ->
                                val selected = retryCount == count
                                LiquidCapsulePill(
                                    text = "$count 次",
                                    foregroundColor = if (selected) colors.accent else colors.secondaryText,
                                    fillColor = if (selected) colors.accentFill else colors.subtleSurface,
                                    borderColor = if (selected) colors.accentBorder else colors.hairline,
                                    enabled = !isCheckingIn,
                                    onClick = { onUpdate(concurrency, staggerMs, count) },
                                )
                            }
                        }
                    }
                }
            }

            Text(
                text = "账号间并发、账号内串行策略链；仅对网络超时、5xx 或 429 自动退避重试。",
                style = MaterialTheme.typography.bodySmall,
                color = colors.secondaryText,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
        }
    }
}

private fun ticketIcon(kind: TicketKind): ImageVector = when (kind) {
    TicketKind.DYNAMIC_CHECKIN -> Icons.Rounded.QrCode2
    TicketKind.LESSON_ONLY -> Icons.Rounded.MenuBook
    TicketKind.LOGIN -> Icons.Rounded.VpnKey
    TicketKind.UNKNOWN -> Icons.Rounded.Link
}

private fun signStateIcon(state: SignState): ImageVector = when {
    state.isSuccessLike -> Icons.Rounded.CheckCircle
    state.isDryRun -> Icons.Rounded.Science
    else -> Icons.Rounded.WarningAmber
}
