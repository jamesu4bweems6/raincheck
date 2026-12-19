package cn.raincheck.android.ui.screens

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material.icons.rounded.AccountCircle
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Autorenew
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.PersonAdd
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import cn.raincheck.android.ui.components.LiquidCapsulePill
import cn.raincheck.android.ui.components.LiquidElevatedCard
import cn.raincheck.android.ui.components.LiquidEmptyState
import cn.raincheck.android.ui.components.LiquidNoticeBox
import cn.raincheck.android.ui.components.LiquidPrimaryButton
import cn.raincheck.android.ui.components.LiquidSecondaryButton
import cn.raincheck.android.ui.components.LiquidSectionHeader
import cn.raincheck.android.ui.components.LiquidSegmentedControl
import cn.raincheck.android.ui.components.editionDisplayName
import cn.raincheck.android.ui.components.GlassControl
import cn.raincheck.android.ui.components.glassControl
import cn.raincheck.android.ui.theme.LiquidMetrics
import cn.raincheck.android.ui.theme.LiquidTheme
import cn.raincheck.android.viewmodel.RainCheckUiState
import cn.raincheck.android.viewmodel.RainCheckViewModel
import cn.raincheck.core.Account
import cn.raincheck.core.CredentialExpiryParser
import cn.raincheck.core.RenewalPolicy
import cn.raincheck.core.RenewalState
import cn.raincheck.core.nowMillis

private sealed interface AccountSheetRoute {
    data object PhoneLogin : AccountSheetRoute
    data object ManualCreate : AccountSheetRoute
    data class ManualEdit(val account: Account) : AccountSheetRoute
}

@Composable
fun AccountsScreen(
    state: RainCheckUiState,
    vm: RainCheckViewModel,
    modifier: Modifier = Modifier,
) {
    val colors = LiquidTheme.colors
    var activeSheet by remember { mutableStateOf<AccountSheetRoute?>(null) }
    var pendingDelete by remember { mutableStateOf<Account?>(null) }
    var showAddMenu by remember { mutableStateOf(false) }

    val enabledCount = remember(state.accounts) { state.accounts.count { it.enabled } }

    Column(modifier = modifier.fillMaxSize()) {
        // 账号页操作
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(
                    start = LiquidMetrics.pageHorizontalPadding,
                    end = LiquidMetrics.pageHorizontalPadding,
                    top = 14.dp,
                    bottom = 8.dp,
                ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "账号",
                style = MaterialTheme.typography.headlineLarge,
                color = colors.primaryText,
                maxLines = 1,
            )

            // 先为加号保留完整的点击区域，验证进度变长时只收紧中间的按钮。
            Box(
                modifier = Modifier.weight(1f).padding(start = 8.dp, end = 16.dp),
                contentAlignment = Alignment.CenterEnd,
            ) {
                if (state.accounts.isNotEmpty()) {
                    LiquidCapsulePill(
                        text = if (state.isVerifyingAllAccounts) {
                            "验证中 ${state.verificationTotal - state.verifyingAccountIds.size}/${state.verificationTotal}"
                        } else "验证全部凭据",
                        icon = Icons.Rounded.VerifiedUser,
                        foregroundColor = colors.accent,
                        fillColor = colors.accentFill,
                        borderColor = colors.accentBorder,
                        minHeight = 40.dp,
                        enabled = state.canStartCredentialBatch && !state.isCheckingIn && state.accounts.any { it.hasCredential },
                        onClick = vm::verifyAllAccounts,
                    )
                }
            }

            Box {
                IconButton(onClick = { showAddMenu = true }, modifier = Modifier.glassControl(GlassControl.Secondary)) {
                    Icon(
                        imageVector = Icons.Rounded.Add,
                        contentDescription = "添加账号",
                        tint = colors.accent,
                        modifier = Modifier.size(24.dp),
                    )
                }

                DropdownMenu(
                    expanded = showAddMenu,
                    onDismissRequest = { showAddMenu = false },
                    shape = RoundedCornerShape(16.dp),
                    containerColor = colors.elevatedSurface,
                    border = BorderStroke(LiquidMetrics.hairlineWidth, colors.hairline),
                ) {
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = "手机号登录",
                                style = MaterialTheme.typography.bodyMedium,
                                color = colors.primaryText,
                            )
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Rounded.Smartphone,
                                contentDescription = null,
                                tint = colors.primaryText,
                                modifier = Modifier.size(20.dp),
                            )
                        },
                        onClick = {
                            showAddMenu = false
                            activeSheet = AccountSheetRoute.PhoneLogin
                        },
                    )

                    DropdownMenuItem(
                        text = {
                            Text(
                                text = "手动导入",
                                style = MaterialTheme.typography.bodyMedium,
                                color = colors.primaryText,
                            )
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Rounded.Key,
                                contentDescription = null,
                                tint = colors.primaryText,
                                modifier = Modifier.size(20.dp),
                            )
                        },
                        onClick = {
                            showAddMenu = false
                            activeSheet = AccountSheetRoute.ManualCreate
                        },
                    )
                }
            }
        }

        if (state.accounts.isEmpty()) {
            AccountsEmptyView(
                storageError = state.storageError,
                onDismissStorageError = vm::dismissStorageError,
                onPhoneLogin = { activeSheet = AccountSheetRoute.PhoneLogin },
                onManualImport = { activeSheet = AccountSheetRoute.ManualCreate },
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
            )
        } else {
            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentPadding = PaddingValues(
                    start = LiquidMetrics.pageHorizontalPadding,
                    end = LiquidMetrics.pageHorizontalPadding,
                    top = 8.dp,
                    bottom = LiquidMetrics.scrollBottomPadding,
                ),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (state.storageError != null) {
                    item(key = "storage-error") {
                        StorageErrorNotice(
                            message = state.storageError,
                            onDismiss = vm::dismissStorageError,
                        )
                    }
                }

                item(key = "auto-renewal-card") {
                    AutoRenewalControlCard(
                        enabled = state.autoRenewalEnabled,
                        intervalHours = state.autoRenewalIntervalHours,
                        lastRunAt = state.lastAutoRenewalAt,
                        isRenewing = state.isRenewingAccounts,
                        expiredCount = state.accounts.count { it.enabled && it.isAuthInvalidated },
                        canRenew = state.canStartCredentialBatch && state.accounts.any { it.enabled && it.hasCredential },
                        onToggleEnabled = vm::setAutoRenewalEnabled,
                        onSelectIntervalHours = vm::setAutoRenewalIntervalHours,
                        onRenewNow = { vm.renewAllAccounts(force = true) },
                    )
                }

                item(key = "accounts-section-header") {
                    LiquidSectionHeader(
                        title = "我的账号",
                        trailing = "已启用 $enabledCount / ${state.accounts.size}",
                    )
                }

                item(key = "accounts-group-card") {
                    LiquidElevatedCard(
                        modifier = Modifier.fillMaxWidth(),
                        cornerRadius = LiquidMetrics.cornerRadiusCard,
                    ) {
                        state.accounts.forEachIndexed { index, account ->
                            if (index > 0) {
                                HorizontalDivider(
                                    modifier = Modifier.padding(start = 66.dp),
                                    thickness = LiquidMetrics.hairlineWidth,
                                    color = colors.hairline,
                                )
                            }

                            AccountListRow(
                                account = account,
                                progressLabel = when {
                                    account.id !in state.verifyingAccountIds -> null
                                    state.isRenewingAccounts -> "续期中"
                                    else -> "验证中"
                                },
                                verification = state.verificationResults[account.id],
                                canVerify = !state.isRenewingAccounts && !state.isVerifyingAllAccounts,
                                onToggleEnabled = { enabled ->
                                    vm.toggleAccountEnabled(account.id, enabled)
                                },
                                onVerify = { vm.verifyAccount(account.id) },
                                onEdit = { activeSheet = AccountSheetRoute.ManualEdit(account) },
                                onRequestDelete = { pendingDelete = account },
                            )
                        }
                    }
                }

                item(key = "accounts-bottom-actions") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        LiquidPrimaryButton(
                            text = "验证码登录",
                            icon = Icons.Rounded.Smartphone,
                            fullWidth = true,
                            horizontalPadding = LiquidMetrics.buttonCompactHorizontalPadding,
                            onClick = { activeSheet = AccountSheetRoute.PhoneLogin },
                            modifier = Modifier.weight(1f),
                        )

                        LiquidSecondaryButton(
                            text = "手动导入",
                            icon = Icons.Rounded.Key,
                            fullWidth = true,
                            horizontalPadding = LiquidMetrics.buttonCompactHorizontalPadding,
                            onClick = { activeSheet = AccountSheetRoute.ManualCreate },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }
    }

    when (val route = activeSheet) {
        AccountSheetRoute.PhoneLogin -> PhoneLoginSheet(
            vm = vm,
            onDismiss = { activeSheet = null },
        )

        AccountSheetRoute.ManualCreate -> ManualImportSheet(
            vm = vm,
            editing = null,
            onDismiss = { activeSheet = null },
        )

        is AccountSheetRoute.ManualEdit -> ManualImportSheet(
            vm = vm,
            editing = route.account,
            onDismiss = { activeSheet = null },
        )

        null -> Unit
    }

    pendingDelete?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            containerColor = colors.elevatedSurface,
            shape = RoundedCornerShape(LiquidMetrics.cornerRadiusCard),
            title = {
                Text(
                    text = "删除账号？",
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.primaryText,
                )
            },
            text = {
                Text(
                    text = "将删除「${target.label}」（${target.host}）及其本机保存的登录凭据，此操作不可撤销。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.secondaryText,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        vm.deleteAccount(target.id)
                        pendingDelete = null
                    },
                ) {
                    Text(
                        text = "删除",
                        style = MaterialTheme.typography.labelLarge,
                        color = colors.destructive,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) {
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

@Composable
private fun AccountsEmptyView(
    storageError: String?,
    onDismissStorageError: () -> Unit,
    onPhoneLogin: () -> Unit,
    onManualImport: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .verticalScroll(rememberScrollState())
            .padding(horizontal = LiquidMetrics.pageHorizontalPadding)
            .padding(bottom = LiquidMetrics.scrollBottomPadding),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        if (storageError != null) {
            StorageErrorNotice(
                message = storageError,
                onDismiss = onDismissStorageError,
                modifier = Modifier.padding(bottom = 16.dp),
            )
        }

        LiquidEmptyState(
            icon = Icons.Rounded.PersonAdd,
            title = "暂无账号",
            message = "使用手机号登录，或手动导入已有账号。",
        )

        Spacer(modifier = Modifier.height(8.dp))

        Column(
            modifier = Modifier
                .widthIn(max = 340.dp)
                .fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            LiquidPrimaryButton(
                text = "手机号登录",
                icon = Icons.Rounded.Smartphone,
                fullWidth = true,
                horizontalPadding = LiquidMetrics.buttonHorizontalPadding,
                onClick = onPhoneLogin,
            )

            LiquidSecondaryButton(
                text = "手动导入",
                icon = Icons.Rounded.Key,
                fullWidth = true,
                horizontalPadding = LiquidMetrics.buttonHorizontalPadding,
                onClick = onManualImport,
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AccountListRow(
    account: Account,
    progressLabel: String?,
    verification: RenewalState?,
    canVerify: Boolean,
    onToggleEnabled: (Boolean) -> Unit,
    onVerify: () -> Unit,
    onEdit: () -> Unit,
    onRequestDelete: () -> Unit,
) {
    val colors = LiquidTheme.colors
    var showMenu by remember(account.id) { mutableStateOf(false) }

    val networkError = verification == RenewalState.NETWORK_ERROR
    val isInvalidated = !networkError && (account.enabled || verification != null) && account.isAuthInvalidated
    val hasActiveCredential = account.enabled && account.hasCredential && !networkError && !isInvalidated
    val isExpiringSoon = hasActiveCredential && isAccountExpiringSoon(account)
    val isReady = hasActiveCredential && account.effectiveLastAliveAt != null && !isExpiringSoon

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {},
                onLongClick = { showMenu = true },
            )
            .padding(start = 16.dp, end = 10.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // 38.dp circular avatar
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(CircleShape)
                .background(if (isReady) colors.accentFill else colors.subtleSurface)
                .border(
                    width = LiquidMetrics.hairlineWidth,
                    color = if (isReady) colors.accentBorder else colors.hairline,
                    shape = CircleShape,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = if (account.enabled) {
                    Icons.Rounded.AccountCircle
                } else {
                    Icons.Outlined.AccountCircle
                },
                contentDescription = null,
                tint = if (isReady) colors.accent else colors.secondaryText,
                modifier = Modifier.size(20.dp),
            )
        }

        Spacer(modifier = Modifier.width(12.dp))

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = account.label,
                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
                color = if (account.enabled) colors.primaryText else colors.secondaryText,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )

            Text(
                text = "${editionDisplayName(account.host)} · ${account.host}",
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Normal),
                color = colors.secondaryText,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                AccountStatusBadge(
                    caption = when {
                        networkError -> "网络异常"
                        !account.hasCredential -> "无凭据"
                        isInvalidated -> "需重新登录"
                        !account.enabled && verification == RenewalState.RENEWED -> "已停用 · 有效"
                        !account.enabled -> "已停用"
                        isExpiringSoon -> "即将过期"
                        isReady -> "已就绪"
                        else -> "待验证"
                    },
                    progressLabel = progressLabel,
                    isReady = isReady,
                    isInvalidated = isInvalidated,
                    isWarning = isExpiringSoon || networkError,
                )

                Text(
                    text = account.authKindLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.tertiaryText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        Spacer(modifier = Modifier.width(8.dp))

        Switch(
            checked = account.enabled,
            onCheckedChange = onToggleEnabled,
            colors = SwitchDefaults.colors(
                checkedThumbColor = colors.onAccent,
                checkedTrackColor = colors.accent,
                checkedBorderColor = colors.accent,
                uncheckedThumbColor = if (colors.isDark) Color(0xFFD1D1D1) else Color.White,
                uncheckedTrackColor = colors.subtleSurface,
                uncheckedBorderColor = colors.hairline,
            ),
            modifier = Modifier.semantics {
                contentDescription = "启用 ${account.label}"
            },
        )

        Box {
            IconButton(
                onClick = { showMenu = true },
                modifier = Modifier.size(36.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.MoreHoriz,
                    contentDescription = "账号操作",
                    tint = colors.secondaryText,
                    modifier = Modifier.size(20.dp),
                )
            }

            DropdownMenu(
                expanded = showMenu,
                onDismissRequest = { showMenu = false },
                shape = RoundedCornerShape(16.dp),
                containerColor = colors.elevatedSurface,
                border = BorderStroke(LiquidMetrics.hairlineWidth, colors.hairline),
            ) {
                DropdownMenuItem(
                    text = {
                        Text(
                            text = "验证凭据",
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.primaryText,
                        )
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Rounded.VerifiedUser,
                            contentDescription = null,
                            tint = colors.primaryText,
                            modifier = Modifier.size(19.dp),
                        )
                    },
                    enabled = canVerify && progressLabel == null,
                    onClick = {
                        showMenu = false
                        onVerify()
                    },
                )

                DropdownMenuItem(
                    text = {
                        Text(
                            text = "编辑",
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.primaryText,
                        )
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Rounded.Edit,
                            contentDescription = null,
                            tint = colors.primaryText,
                            modifier = Modifier.size(19.dp),
                        )
                    },
                    onClick = {
                        showMenu = false
                        onEdit()
                    },
                )

                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 4.dp),
                    thickness = LiquidMetrics.hairlineWidth,
                    color = colors.hairline,
                )

                DropdownMenuItem(
                    text = {
                        Text(
                            text = "删除",
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.destructive,
                        )
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Rounded.DeleteOutline,
                            contentDescription = null,
                            tint = colors.destructive,
                            modifier = Modifier.size(19.dp),
                        )
                    },
                    onClick = {
                        showMenu = false
                        onRequestDelete()
                    },
                )
            }
        }
    }
}

@Composable
private fun AutoRenewalControlCard(
    enabled: Boolean,
    intervalHours: Int,
    lastRunAt: Long?,
    isRenewing: Boolean,
    expiredCount: Int,
    canRenew: Boolean,
    onToggleEnabled: (Boolean) -> Unit,
    onSelectIntervalHours: (Int) -> Unit,
    onRenewNow: () -> Unit,
) {
    val colors = LiquidTheme.colors
    val rotation = if (isRenewing) rememberInfiniteTransition(label = "renew").animateFloat(
        initialValue = 0f, targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(950, easing = LinearEasing)), label = "rotation",
    ) else null
    LiquidElevatedCard(
        modifier = Modifier.fillMaxWidth(),
        cornerRadius = LiquidMetrics.cornerRadiusCard,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(if (enabled) colors.accentFill else colors.subtleSurface)
                            .border(
                                width = LiquidMetrics.hairlineWidth,
                                color = if (enabled) colors.accentBorder else colors.hairline,
                                shape = CircleShape,
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Autorenew,
                            contentDescription = null,
                            tint = if (enabled) colors.accent else colors.secondaryText,
                            modifier = Modifier.size(20.dp).graphicsLayer { rotationZ = rotation?.value ?: 0f },
                        )
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = "凭据自动续期",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.primaryText,
                            maxLines = 1,
                        )
                        Text(
                            text = when {
                                expiredCount > 0 -> "有 $expiredCount 个账号凭据已失效，请重新登录"
                                !enabled -> "已暂停自动续期"
                                lastRunAt != null -> "上次续期 ${formatRelativeMillis(lastRunAt)}"
                                else -> "每 ${intervalHours} 小时自动续期"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = if (expiredCount > 0) colors.destructive else colors.secondaryText,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                Spacer(modifier = Modifier.width(8.dp))

                Switch(
                    checked = enabled,
                    onCheckedChange = onToggleEnabled,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = colors.onAccent,
                        checkedTrackColor = colors.accent,
                        checkedBorderColor = colors.accent,
                        uncheckedThumbColor = if (colors.isDark) Color(0xFFD1D1D1) else Color.White,
                        uncheckedTrackColor = colors.subtleSurface,
                        uncheckedBorderColor = colors.hairline,
                    ),
                    modifier = Modifier.semantics {
                        contentDescription = "开启凭据自动续期"
                    },
                )
            }

            androidx.compose.animation.AnimatedVisibility(visible = enabled) {
                LiquidSegmentedControl(
                    options = RenewalPolicy.PRESET_INTERVAL_HOURS,
                    selected = intervalHours,
                    labelOf = { "${it}h" },
                    onSelect = onSelectIntervalHours,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = if (enabled) "续期间隔 · $intervalHours 小时" else "手动续期",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.secondaryText,
                    modifier = Modifier.weight(1f),
                )
                LiquidCapsulePill(
                    text = if (isRenewing) "续期中…" else "立即续期",
                    foregroundColor = colors.accent,
                    fillColor = colors.accentFill,
                    borderColor = colors.accentBorder,
                    enabled = canRenew,
                    onClick = onRenewNow,
                )
            }
        }
    }
}

private fun isAccountExpiringSoon(account: Account): Boolean {
    val exp = account.credentialExpiresAt
        ?: CredentialExpiryParser.parseJwtExpiryMillis(account.bearer)
        ?: return false
    return (exp - nowMillis()) <= RenewalPolicy.DEFAULT_RENEW_BEFORE_EXPIRY_MS
}

private fun formatRelativeMillis(timestampMs: Long): String {
    val delta = (nowMillis() - timestampMs).coerceAtLeast(0L)
    val minutes = delta / 60_000L
    val hours = minutes / 60L
    val days = hours / 24L
    return when {
        minutes < 1L -> "刚刚"
        minutes < 60L -> "${minutes}分钟前"
        hours < 24L -> "${hours}小时前"
        else -> "${days}天前"
    }
}

@Composable
private fun AccountStatusBadge(
    caption: String,
    progressLabel: String?,
    isReady: Boolean,
    isInvalidated: Boolean,
    isWarning: Boolean,
) {
    val colors = LiquidTheme.colors
    val isVerifying = progressLabel != null
    val fgColor = when {
        isVerifying -> colors.secondaryText
        isInvalidated -> colors.destructive
        isWarning -> colors.warning
        isReady -> colors.accent
        else -> colors.secondaryText
    }
    val bgColor = when {
        isVerifying -> colors.subtleSurface
        isInvalidated -> colors.destructiveFill
        isWarning -> colors.warningFill
        isReady -> colors.accentFill
        else -> colors.subtleSurface
    }
    val borderColor = when {
        isVerifying -> colors.hairline
        isInvalidated -> colors.destructiveBorder
        isWarning -> colors.warningBorder
        isReady -> colors.accentBorder
        else -> colors.hairline
    }

    Row(
        modifier = Modifier
            .clip(CircleShape)
            .background(bgColor)
            .border(width = 0.5.dp, color = borderColor, shape = CircleShape)
            .padding(horizontal = 8.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (isVerifying) {
            CircularProgressIndicator(
                modifier = Modifier.size(10.dp),
                strokeWidth = 1.5.dp,
                color = colors.secondaryText,
            )
        }
        Text(
            text = progressLabel ?: caption,
            style = MaterialTheme.typography.labelSmall,
            color = fgColor,
            maxLines = 1,
        )
    }
}

@Composable
private fun StorageErrorNotice(
    message: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LiquidTheme.colors
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        LiquidNoticeBox(
            message = "本机加密存储异常：$message",
            icon = Icons.Rounded.ErrorOutline,
            tint = colors.destructive,
            textColor = colors.primaryText,
            fillColor = colors.destructiveFill,
            borderColor = colors.destructiveBorder,
        )
        Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
            LiquidCapsulePill(
                text = "知道了",
                onClick = onDismiss,
            )
        }
    }
}
