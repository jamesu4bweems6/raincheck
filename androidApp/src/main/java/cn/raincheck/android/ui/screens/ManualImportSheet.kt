package cn.raincheck.android.ui.screens

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.UnfoldMore
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import cn.raincheck.android.ui.components.LiquidCapsulePill
import cn.raincheck.android.ui.components.LiquidElevatedCard
import cn.raincheck.android.ui.components.LiquidPrimaryButton
import cn.raincheck.android.ui.components.LiquidSectionHeader
import cn.raincheck.android.ui.components.editionDisplayName
import cn.raincheck.android.ui.theme.LiquidMetrics
import cn.raincheck.android.ui.theme.LiquidTheme
import cn.raincheck.android.ui.theme.monospaced
import cn.raincheck.android.viewmodel.RainCheckViewModel
import cn.raincheck.core.Account
import cn.raincheck.core.CredentialSanitizer
import cn.raincheck.core.Edition
import cn.raincheck.core.nowMillis
import cn.raincheck.core.randomId

private const val CUSTOM_EDITION_ID = "__custom__"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ManualImportSheet(
    vm: RainCheckViewModel,
    editing: Account? = null,
    onDismiss: () -> Unit,
) {
    val colors = LiquidTheme.colors
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    val availableEditions = remember(vm.editions) {
        vm.editions.ifEmpty { Edition.presets }
    }

    val initialEditionPair = remember(editing?.id, availableEditions, vm.defaultEdition) {
        if (editing != null) {
            val matched = availableEditions.firstOrNull {
                it.host.equals(editing.host, ignoreCase = true) &&
                    it.scheme.equals(editing.scheme, ignoreCase = true)
            }
            if (matched != null) {
                matched.id to ""
            } else {
                CUSTOM_EDITION_ID to editing.host
            }
        } else {
            val defaultId = availableEditions.firstOrNull { it.id == vm.defaultEdition.id }?.id
                ?: availableEditions.firstOrNull()?.id
                ?: "www"
            defaultId to ""
        }
    }

    var selectedEditionId by remember(editing?.id) { mutableStateOf(initialEditionPair.first) }
    var customHost by remember(editing?.id) { mutableStateOf(initialEditionPair.second) }
    var label by remember(editing?.id) { mutableStateOf(editing?.label.orEmpty()) }
    var note by remember(editing?.id) { mutableStateOf(editing?.note.orEmpty()) }
    var bearerInput by remember(editing?.id) { mutableStateOf(editing?.bearer.orEmpty()) }
    var sessionIdInput by remember(editing?.id) { mutableStateOf(editing?.sessionId.orEmpty()) }
    var csrfTokenInput by remember(editing?.id) { mutableStateOf(editing?.csrfToken.orEmpty()) }
    var errorMessage by remember(editing?.id) { mutableStateOf<String?>(null) }
    var showEditionMenu by remember { mutableStateOf(false) }

    val cleanedBearer = CredentialSanitizer.cleanBearer(bearerInput)
    val cleanedSessionId = CredentialSanitizer.cleanCookieValue(
        raw = sessionIdInput,
        key = "sessionid",
        allowBareValue = true,
    )
    val cleanedCsrfToken = CredentialSanitizer.cleanCookieValue(
        raw = csrfTokenInput,
        key = "csrftoken",
        allowBareValue = true,
    ) ?: CredentialSanitizer.cleanCookieValue(
        raw = sessionIdInput,
        key = "csrftoken",
        allowBareValue = false,
    )

    val resolvedHostAndScheme: Pair<String, String> = if (selectedEditionId == CUSTOM_EDITION_ID) {
        val (host, scheme) = CredentialSanitizer.cleanHost(customHost)
        val fallbackScheme = editing?.scheme?.takeIf { it.isNotBlank() } ?: "https"
        host to (scheme ?: fallbackScheme)
    } else {
        val preset = availableEditions.firstOrNull { it.id == selectedEditionId }
        if (preset != null) {
            preset.host to preset.scheme
        } else {
            "www.yuketang.cn" to "https"
        }
    }

    val validationError: String? = when {
        resolvedHostAndScheme.first.isEmpty() -> "请填写有效的平台域名。"
        cleanedBearer == null && cleanedSessionId == null -> "请至少填写 Bearer Token 或 SessionID 后再保存。"
        else -> null
    }

    val selectedEditionDisplayLabel = if (selectedEditionId == CUSTOM_EDITION_ID) {
        "自定义域名"
    } else {
        availableEditions.firstOrNull { it.id == selectedEditionId }?.label ?: "雨课堂"
    }

    fun saveAccount() {
        focusManager.clearFocus()
        errorMessage = null
        val currentValidation = validationError
        if (currentValidation != null) {
            errorMessage = currentValidation
            return
        }

        val (targetHost, targetScheme) = resolvedHostAndScheme
        val trimmedLabel = label.trim()
        val resolvedLabel = trimmedLabel.ifEmpty { editionDisplayName(targetHost) }

        val account = Account(
            id = editing?.id ?: randomId(),
            label = resolvedLabel,
            host = targetHost,
            scheme = targetScheme,
            bearer = cleanedBearer,
            sessionId = cleanedSessionId,
            csrfToken = cleanedCsrfToken,
            enabled = editing?.enabled ?: true,
            createdAt = editing?.createdAt ?: nowMillis(),
            lastOkAt = editing?.lastOkAt,
            userId = editing?.userId,
            note = note.trim(),
        )

        runCatching {
            vm.addOrUpdateAccount(account)
        }.onSuccess {
            onDismiss()
        }.onFailure { err ->
            errorMessage = "保存失败：${err.message ?: err.javaClass.simpleName}"
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = colors.canvasBackground,
        contentColor = colors.primaryText,
        dragHandle = {
            BottomSheetDefaults.DragHandle(
                color = colors.tertiaryText.copy(alpha = 0.45f),
            )
        },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .navigationBarsPadding(),
        ) {
            // Inline modal header: "取消" + title + "保存"
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(46.dp)
                    .padding(horizontal = LiquidMetrics.pageHorizontalPadding),
            ) {
                Text(
                    text = "取消",
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                    color = colors.primaryText,
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .clip(CircleShape)
                        .clickable(onClick = onDismiss)
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                )

                Text(
                    text = if (editing == null) "手动导入" else "编辑账号",
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.primaryText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.align(Alignment.Center),
                )

                val canSave = validationError == null
                Text(
                    text = "保存",
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = if (canSave) colors.accent else colors.tertiaryText,
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .clip(CircleShape)
                        .clickable(enabled = canSave, onClick = { saveAccount() })
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                )
            }

            HorizontalDivider(
                thickness = LiquidMetrics.hairlineWidth,
                color = colors.hairline,
            )

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = LiquidMetrics.pageHorizontalPadding)
                    .padding(top = 18.dp, bottom = LiquidMetrics.sheetScrollBottomPadding),
                verticalArrangement = Arrangement.spacedBy(LiquidMetrics.sectionSpacing),
            ) {
                // Card 1: 基本信息
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    LiquidSectionHeader(title = "基本信息")

                    LiquidElevatedCard(
                        modifier = Modifier.fillMaxWidth(),
                        cornerRadius = LiquidMetrics.cornerRadiusCard,
                    ) {
                        // Edition dropdown row
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { showEditionMenu = true }
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "雨课堂平台",
                                style = MaterialTheme.typography.bodyMedium,
                                color = colors.primaryText,
                            )

                            Spacer(modifier = Modifier.weight(1f))

                            Box {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Text(
                                        text = selectedEditionDisplayLabel,
                                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                        color = colors.accent,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Icon(
                                        imageVector = Icons.Rounded.UnfoldMore,
                                        contentDescription = "选择雨课堂平台",
                                        tint = colors.accent,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }

                                DropdownMenu(
                                    expanded = showEditionMenu,
                                    onDismissRequest = { showEditionMenu = false },
                                    shape = RoundedCornerShape(16.dp),
                                    containerColor = colors.elevatedSurface,
                                    border = BorderStroke(LiquidMetrics.hairlineWidth, colors.hairline),
                                ) {
                                    availableEditions.forEach { edition ->
                                        val isSelected = selectedEditionId == edition.id
                                        DropdownMenuItem(
                                            text = {
                                                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                                    Text(
                                                        text = edition.label,
                                                        style = MaterialTheme.typography.bodyMedium.copy(
                                                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                                        ),
                                                        color = if (isSelected) colors.accent else colors.primaryText,
                                                    )
                                                    Text(
                                                        text = edition.host,
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = colors.tertiaryText,
                                                    )
                                                }
                                            },
                                            trailingIcon = if (isSelected) {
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
                                            onClick = {
                                                showEditionMenu = false
                                                selectedEditionId = edition.id
                                                errorMessage = null
                                            },
                                        )
                                    }

                                    HorizontalDivider(
                                        modifier = Modifier.padding(vertical = 4.dp),
                                        thickness = LiquidMetrics.hairlineWidth,
                                        color = colors.hairline,
                                    )

                                    val isCustomSelected = selectedEditionId == CUSTOM_EDITION_ID
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                text = "自定义域名",
                                                style = MaterialTheme.typography.bodyMedium.copy(
                                                    fontWeight = if (isCustomSelected) FontWeight.SemiBold else FontWeight.Normal,
                                                ),
                                                color = if (isCustomSelected) colors.accent else colors.primaryText,
                                            )
                                        },
                                        trailingIcon = if (isCustomSelected) {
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
                                        onClick = {
                                            showEditionMenu = false
                                            selectedEditionId = CUSTOM_EDITION_ID
                                            errorMessage = null
                                        },
                                    )
                                }
                            }
                        }

                        if (selectedEditionId == CUSTOM_EDITION_ID) {
                            FormRowDivider()
                            FormTextFieldRow(
                                value = customHost,
                                onValueChange = {
                                    customHost = it
                                    errorMessage = null
                                },
                                placeholder = "例如：pro.yuketang.cn",
                                textStyle = MaterialTheme.typography.bodyMedium.monospaced(),
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(
                                    capitalization = KeyboardCapitalization.None,
                                    autoCorrectEnabled = false,
                                    keyboardType = KeyboardType.Uri,
                                    imeAction = ImeAction.Next,
                                ),
                            )
                        }

                        FormRowDivider()

                        FormTextFieldRow(
                            value = label,
                            onValueChange = {
                                label = it
                                errorMessage = null
                            },
                            placeholder = "账号备注（选填）",
                            textStyle = MaterialTheme.typography.bodyMedium,
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                        )

                        FormRowDivider()

                        FormTextFieldRow(
                            value = note,
                            onValueChange = {
                                note = it
                                errorMessage = null
                            },
                            placeholder = "补充说明（选填）",
                            textStyle = MaterialTheme.typography.bodyMedium,
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                        )
                    }
                }

                // Card 2: 登录凭据
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    LiquidSectionHeader(title = "登录凭据")

                    LiquidElevatedCard(
                        modifier = Modifier.fillMaxWidth(),
                        cornerRadius = LiquidMetrics.cornerRadiusCard,
                    ) {
                        // Bearer Token row + inline paste pill
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            FormBasicInput(
                                value = bearerInput,
                                onValueChange = {
                                    bearerInput = it
                                    errorMessage = null
                                },
                                placeholder = "Bearer Token（支持自动清理前缀）",
                                textStyle = MaterialTheme.typography.bodySmall.monospaced(),
                                singleLine = false,
                                minLines = 2,
                                maxLines = 4,
                                keyboardOptions = KeyboardOptions(
                                    capitalization = KeyboardCapitalization.None,
                                    autoCorrectEnabled = false,
                                    keyboardType = KeyboardType.Ascii,
                                    imeAction = ImeAction.Next,
                                ),
                                modifier = Modifier.weight(1f),
                            )

                            PasteAccentPill(
                                onClick = {
                                    val pasted = readClipboardText(context) ?: return@PasteAccentPill
                                    errorMessage = null
                                    bearerInput = CredentialSanitizer.cleanBearer(pasted) ?: pasted.trim()
                                },
                            )
                        }

                        FormRowDivider()

                        // sessionid row + inline paste pill (auto-extracts csrftoken when empty)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            FormBasicInput(
                                value = sessionIdInput,
                                onValueChange = {
                                    sessionIdInput = it
                                    errorMessage = null
                                },
                                placeholder = "sessionid（支持直接粘贴整段 Cookie）",
                                textStyle = MaterialTheme.typography.bodySmall.monospaced(),
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(
                                    capitalization = KeyboardCapitalization.None,
                                    autoCorrectEnabled = false,
                                    keyboardType = KeyboardType.Ascii,
                                    imeAction = ImeAction.Next,
                                ),
                                modifier = Modifier.weight(1f),
                            )

                            PasteAccentPill(
                                onClick = {
                                    val pasted = readClipboardText(context) ?: return@PasteAccentPill
                                    errorMessage = null
                                    sessionIdInput = CredentialSanitizer.cleanCookieValue(
                                        raw = pasted,
                                        key = "sessionid",
                                        allowBareValue = true,
                                    ) ?: pasted.trim()
                                    if (csrfTokenInput.trim().isEmpty()) {
                                        val extractedCsrf = CredentialSanitizer.cleanCookieValue(
                                            raw = pasted,
                                            key = "csrftoken",
                                            allowBareValue = false,
                                        )
                                        if (extractedCsrf != null) {
                                            csrfTokenInput = extractedCsrf
                                        }
                                    }
                                },
                            )
                        }

                        FormRowDivider()

                        // csrftoken row
                        FormTextFieldRow(
                            value = csrfTokenInput,
                            onValueChange = {
                                csrfTokenInput = it
                                errorMessage = null
                            },
                            placeholder = "csrftoken（可选）",
                            textStyle = MaterialTheme.typography.bodySmall.monospaced(),
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(
                                capitalization = KeyboardCapitalization.None,
                                autoCorrectEnabled = false,
                                keyboardType = KeyboardType.Ascii,
                                imeAction = ImeAction.Done,
                            ),
                        )
                    }

                    // Live validation / storage footer
                    val displayedMessage = errorMessage ?: validationError
                    if (displayedMessage != null) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.Top,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Info,
                                contentDescription = null,
                                tint = colors.primaryText,
                                modifier = Modifier
                                    .padding(top = 1.dp)
                                    .size(15.dp),
                            )
                            Text(
                                text = displayedMessage,
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.primaryText,
                            )
                        }
                    } else {
                        Text(
                            text = "凭据仅保存在本机加密存储，不会写入导出日志。",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.secondaryText,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                }

                // Bottom full-width primary button
                LiquidPrimaryButton(
                    text = if (editing == null) "保存并导入账号" else "保存修改",
                    icon = Icons.Rounded.CheckCircle,
                    enabled = validationError == null,
                    fullWidth = true,
                    horizontalPadding = LiquidMetrics.buttonHorizontalPadding,
                    onClick = { saveAccount() },
                )
            }
        }
    }
}

@Composable
private fun FormRowDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(start = 16.dp),
        thickness = LiquidMetrics.hairlineWidth,
        color = LiquidTheme.colors.hairline,
    )
}

@Composable
private fun FormTextFieldRow(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    textStyle: TextStyle,
    singleLine: Boolean,
    keyboardOptions: KeyboardOptions,
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        FormBasicInput(
            value = value,
            onValueChange = onValueChange,
            placeholder = placeholder,
            textStyle = textStyle,
            singleLine = singleLine,
            keyboardOptions = keyboardOptions,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun FormBasicInput(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    textStyle: TextStyle,
    singleLine: Boolean,
    keyboardOptions: KeyboardOptions,
    modifier: Modifier = Modifier,
    minLines: Int = 1,
    maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE,
) {
    val colors = LiquidTheme.colors
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        singleLine = singleLine,
        minLines = minLines,
        maxLines = maxLines,
        textStyle = textStyle.copy(color = colors.primaryText),
        cursorBrush = SolidColor(colors.accent),
        keyboardOptions = keyboardOptions,
        modifier = modifier,
        decorationBox = { innerTextField ->
            Box(contentAlignment = Alignment.CenterStart) {
                if (value.isEmpty()) {
                    Text(
                        text = placeholder,
                        style = textStyle,
                        color = colors.tertiaryText,
                        maxLines = if (singleLine) 1 else 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                innerTextField()
            }
        },
    )
}

@Composable
private fun PasteAccentPill(
    onClick: () -> Unit,
) {
    val colors = LiquidTheme.colors
    LiquidCapsulePill(
        text = "粘贴",
        icon = Icons.Rounded.ContentPaste,
        foregroundColor = colors.accent,
        fillColor = colors.accentFill,
        borderColor = colors.accentBorder,
        borderWidth = LiquidMetrics.hairlineWidth,
        minWidth = 74.dp,
        minHeight = 34.dp,
        horizontalPadding = 14.dp,
        verticalPadding = 7.dp,
        tabular = false,
        onClick = onClick,
    )
}

private fun readClipboardText(context: Context): String? {
    val manager = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return null
    val clip = manager.primaryClip ?: return null
    if (clip.itemCount <= 0) return null
    return clip.getItemAt(0)?.coerceToText(context)?.toString()
}
