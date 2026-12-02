package cn.raincheck.android.ui.screens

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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import cn.raincheck.android.ui.components.LiquidCanvas
import cn.raincheck.android.ui.components.LiquidCapsulePill
import cn.raincheck.android.ui.components.LiquidElevatedCard
import cn.raincheck.android.ui.components.LiquidEmptyState
import cn.raincheck.android.ui.components.LiquidNoticeBox
import cn.raincheck.android.ui.components.LiquidPrimaryButton
import cn.raincheck.android.ui.components.LiquidSecondaryButton
import cn.raincheck.android.ui.components.LiquidSectionHeader
import cn.raincheck.android.ui.components.editionDisplayName
import cn.raincheck.android.ui.theme.LiquidMetrics
import cn.raincheck.android.ui.theme.LiquidTheme
import cn.raincheck.android.viewmodel.RainCheckUiState
import cn.raincheck.android.viewmodel.RainCheckViewModel
import cn.raincheck.core.Account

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

    LiquidCanvas(modifier = modifier) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Top bar: large title "账号" + trailing "+" menu
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(
                        start = LiquidMetrics.pageHorizontalPadding,
                        end = 12.dp,
                        top = 12.dp,
                        bottom = 8.dp,
                    ),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "账号",
                    style = MaterialTheme.typography.headlineLarge,
                    color = colors.primaryText,
                    maxLines = 1,
                )

                Box {
                    IconButton(onClick = { showAddMenu = true }) {
                        Icon(
                            imageVector = Icons.Rounded.Add,
                            contentDescription = "添加账号",
                            tint = colors.primaryText,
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
                                    text = "手机号验证码登录",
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

                    item(key = "accounts-section-header") {
                        LiquidSectionHeader(
                            title = "共 ${state.accounts.size} 个 · 已启用 $enabledCount 个",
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
                                    isVerifying = account.id in state.verifyingAccountIds,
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
            title = "还没有账号",
            message = "点击右上角 + 或下方按钮，通过手机号验证码登录或手动导入凭据，集中管理多个雨课堂账号。",
        )

        Spacer(modifier = Modifier.height(8.dp))

        Column(
            modifier = Modifier
                .widthIn(max = 340.dp)
                .fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            LiquidPrimaryButton(
                text = "手机号验证码登录",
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
    isVerifying: Boolean,
    onToggleEnabled: (Boolean) -> Unit,
    onVerify: () -> Unit,
    onEdit: () -> Unit,
    onRequestDelete: () -> Unit,
) {
    val colors = LiquidTheme.colors
    var showMenu by remember(account.id) { mutableStateOf(false) }

    val isReady = account.enabled && account.hasCredential && account.lastOkAt != null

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
                    account = account,
                    isVerifying = isVerifying,
                    isReady = isReady,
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
                checkedThumbColor = Color.White,
                checkedTrackColor = colors.accent,
                checkedBorderColor = colors.accent,
                uncheckedThumbColor = if (colors.isDark) Color(0xFFD1D1D6) else Color.White,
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
                    enabled = !isVerifying,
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
private fun AccountStatusBadge(
    account: Account,
    isVerifying: Boolean,
    isReady: Boolean,
) {
    val colors = LiquidTheme.colors
    val emphasized = isReady && !isVerifying
    val fgColor = if (emphasized) colors.accent else colors.secondaryText
    val bgColor = if (emphasized) colors.accentFill else colors.subtleSurface
    val borderColor = if (emphasized) colors.accentBorder else colors.hairline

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
            Text(
                text = "验证中",
                style = MaterialTheme.typography.labelSmall,
                color = fgColor,
                maxLines = 1,
            )
        } else {
            Text(
                text = statusCaption(account),
                style = MaterialTheme.typography.labelSmall,
                color = fgColor,
                maxLines = 1,
            )
        }
    }
}

private fun statusCaption(account: Account): String = when {
    !account.enabled -> "已停用"
    !account.hasCredential -> "待验证"
    account.lastOkAt != null -> "已就绪"
    else -> "待验证"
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
