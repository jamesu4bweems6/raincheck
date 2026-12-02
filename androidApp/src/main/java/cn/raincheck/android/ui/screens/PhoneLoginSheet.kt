package cn.raincheck.android.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import cn.raincheck.android.ui.components.LiquidGlassCard
import cn.raincheck.android.ui.components.LiquidNoticeBox
import cn.raincheck.android.ui.components.LiquidPrimaryButton
import cn.raincheck.android.ui.components.LiquidSecondaryButton
import cn.raincheck.android.ui.theme.LiquidMetrics
import cn.raincheck.android.ui.theme.LiquidTheme
import cn.raincheck.android.ui.theme.monospaced
import cn.raincheck.android.viewmodel.RainCheckViewModel
import cn.raincheck.core.CaptchaToken
import cn.raincheck.core.Edition
import cn.raincheck.core.PhoneLoginClient
import cn.raincheck.core.PhoneLoginException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PhoneLoginSheet(
    vm: RainCheckViewModel,
    onDismiss: () -> Unit,
) {
    val colors = LiquidTheme.colors
    val focusManager = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val smsCodeFocusRequester = remember { FocusRequester() }

    val availableEditions = remember(vm.editions) {
        vm.editions.ifEmpty { Edition.presets }
    }
    val initialEdition = remember(availableEditions, vm.defaultEdition) {
        availableEditions.firstOrNull { it.id == vm.defaultEdition.id }
            ?: availableEditions.firstOrNull { it.id == "www" }
            ?: availableEditions.firstOrNull()
            ?: Edition.WWW
    }

    var selectedEdition by remember { mutableStateOf(initialEdition) }
    var showEditionMenu by remember { mutableStateOf(false) }
    var phoneInput by remember { mutableStateOf("") }
    var smsCodeInput by remember { mutableStateOf("") }
    var isPhoneFocused by remember { mutableStateOf(false) }
    var isCodeFocused by remember { mutableStateOf(false) }
    var cooldownSeconds by remember { mutableIntStateOf(0) }
    var isSendingCode by remember { mutableStateOf(false) }
    var isSubmittingLogin by remember { mutableStateOf(false) }
    var showCaptcha by remember { mutableStateOf(false) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    var smsJob by remember { mutableStateOf<Job?>(null) }
    var loginJob by remember { mutableStateOf<Job?>(null) }

    DisposableEffect(Unit) {
        onDispose {
            smsJob?.cancel()
            loginJob?.cancel()
        }
    }

    LaunchedEffect(cooldownSeconds > 0) {
        while (cooldownSeconds > 0) {
            delay(1_000L)
            cooldownSeconds = (cooldownSeconds - 1).coerceAtLeast(0)
        }
    }

    val isUnsupportedEdition = PhoneLoginClient.isUnsupportedEdition(selectedEdition)
    val isPhoneValid = PhoneLoginClient.isValidMainlandPhone(phoneInput)
    val isCodeValid = smsCodeInput.length in 4..8 && smsCodeInput.all { it in '0'..'9' }
    val canRequestSmsCode = !isUnsupportedEdition &&
        isPhoneValid &&
        !isSendingCode &&
        !isSubmittingLogin &&
        cooldownSeconds == 0
    val canSubmitLogin = !isUnsupportedEdition &&
        isPhoneValid &&
        isCodeValid &&
        !isSubmittingLogin

    fun launchSendSmsCode(captcha: CaptchaToken) {
        if (isSendingCode) return
        val targetEdition = selectedEdition
        val targetPhone = phoneInput

        smsJob?.cancel()
        smsJob = scope.launch {
            isSendingCode = true
            errorMessage = null
            try {
                withContext(Dispatchers.IO) {
                    vm.phoneLoginClient.sendSmsCode(
                        edition = targetEdition,
                        phone = targetPhone,
                        captcha = captcha,
                    )
                }
                cooldownSeconds = 60
                statusMessage = "验证码已发送至 ${maskPhone(targetPhone)}"
            } catch (ce: CancellationException) {
                throw ce
            } catch (captchaRequired: PhoneLoginException.CaptchaRequired) {
                errorMessage = captchaRequired.message
                showCaptcha = true
            } catch (t: Throwable) {
                errorMessage = t.message?.takeIf { it.isNotBlank() } ?: "发送短信验证码失败"
            } finally {
                isSendingCode = false
            }
        }
    }

    fun handleRequestSmsCode() {
        focusManager.clearFocus()
        errorMessage = null
        if (!canRequestSmsCode) return

        if (PhoneLoginClient.requiresWebCaptcha(selectedEdition)) {
            showCaptcha = true
        } else {
            launchSendSmsCode(CaptchaToken())
        }
    }

    fun triggerSubmitLogin() {
        focusManager.clearFocus()
        if (!canSubmitLogin) return
        val targetEdition = selectedEdition
        val targetPhone = phoneInput
        val targetCode = smsCodeInput

        loginJob?.cancel()
        loginJob = scope.launch {
            isSubmittingLogin = true
            errorMessage = null
            try {
                val account = withContext(Dispatchers.IO) {
                    vm.phoneLoginClient.loginWithSmsCode(
                        edition = targetEdition,
                        phone = targetPhone,
                        code = targetCode,
                    )
                }
                vm.savePhoneLoggedInAccount(account)
                onDismiss()
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                errorMessage = t.message?.takeIf { it.isNotBlank() } ?: "手机号登录失败"
            } finally {
                isSubmittingLogin = false
            }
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
            // Inline modal header: "关闭" + "手机号验证码登录"
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(46.dp)
                    .padding(horizontal = LiquidMetrics.pageHorizontalPadding),
            ) {
                Text(
                    text = "关闭",
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                    color = colors.primaryText,
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .clip(CircleShape)
                        .clickable(onClick = onDismiss)
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                )

                Text(
                    text = "手机号验证码登录",
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.primaryText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.align(Alignment.Center),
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
                // Edition picker row (elevatedSurface, corner 18.dp)
                val pickerShape = RoundedCornerShape(LiquidMetrics.cornerRadiusBanner)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(pickerShape)
                        .background(colors.elevatedSurface)
                        .border(width = 1.dp, color = colors.hairline, shape = pickerShape)
                        .clickable { showEditionMenu = true }
                        .padding(horizontal = 16.dp, vertical = 13.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = "雨课堂平台",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Medium),
                            color = colors.primaryText,
                            maxLines = 1,
                        )
                        Text(
                            text = selectedEdition.host,
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Normal),
                            color = colors.tertiaryText,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    Spacer(modifier = Modifier.width(8.dp))

                    Box {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = selectedEdition.label,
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
                                val isSelected = edition.id == selectedEdition.id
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
                                        if (edition != selectedEdition) {
                                            selectedEdition = edition
                                            errorMessage = null
                                            statusMessage = null
                                        }
                                    },
                                )
                            }
                        }
                    }
                }

                // Conditional unsupported banner (学堂在线)
                if (isUnsupportedEdition) {
                    LiquidNoticeBox(
                        message = "学堂在线暂不支持此方式，请切换雨课堂站点",
                        icon = Icons.Rounded.Info,
                        tint = colors.secondaryText,
                        textColor = colors.secondaryText,
                    )
                }

                // Credentials glass card
                LiquidGlassCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        // Phone input
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = "手机号",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = colors.secondaryText,
                            )

                            MonospacedFieldBox(
                                value = phoneInput,
                                onValueChange = { raw ->
                                    val digits = PhoneLoginClient.cleanPhone(raw)
                                        .filter { it in '0'..'9' }
                                        .take(11)
                                    phoneInput = digits
                                    errorMessage = null
                                },
                                placeholder = "请输入 11 位手机号",
                                focused = isPhoneFocused,
                                onFocusChanged = { isPhoneFocused = it },
                                keyboardOptions = KeyboardOptions(
                                    autoCorrectEnabled = false,
                                    keyboardType = KeyboardType.Number,
                                    imeAction = ImeAction.Next,
                                ),
                                keyboardActions = KeyboardActions(
                                    onNext = { smsCodeFocusRequester.requestFocus() },
                                ),
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }

                        // SMS code row
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = "短信验证码",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = colors.secondaryText,
                            )

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                MonospacedFieldBox(
                                    value = smsCodeInput,
                                    onValueChange = { raw ->
                                        val digits = raw.filter { it in '0'..'9' }.take(8)
                                        smsCodeInput = digits
                                        errorMessage = null
                                    },
                                    placeholder = "6 位验证码",
                                    focused = isCodeFocused,
                                    onFocusChanged = { isCodeFocused = it },
                                    keyboardOptions = KeyboardOptions(
                                        autoCorrectEnabled = false,
                                        keyboardType = KeyboardType.Number,
                                        imeAction = ImeAction.Done,
                                    ),
                                    keyboardActions = KeyboardActions(
                                        onDone = { triggerSubmitLogin() },
                                    ),
                                    modifier = Modifier
                                        .weight(1f)
                                        .focusRequester(smsCodeFocusRequester),
                                )

                                LiquidSecondaryButton(
                                    text = when {
                                        isSendingCode -> "发送中"
                                        cooldownSeconds > 0 -> "${cooldownSeconds}s 后重发"
                                        else -> "获取验证码"
                                    },
                                    onClick = { handleRequestSmsCode() },
                                    enabled = canRequestSmsCode,
                                    loading = isSendingCode,
                                    minWidth = 124.dp,
                                    horizontalPadding = LiquidMetrics.buttonCompactHorizontalPadding,
                                )
                            }
                        }

                        // Inline status strip
                        statusMessage?.takeIf { it.isNotEmpty() }?.let { message ->
                            LiquidNoticeBox(
                                message = message,
                                icon = Icons.Rounded.CheckCircle,
                                tint = colors.accent,
                                textColor = colors.secondaryText,
                                fillColor = colors.accent.copy(alpha = if (colors.isDark) 0.14f else 0.08f),
                                borderColor = Color.Transparent,
                            )
                        }

                        // Inline error strip
                        errorMessage?.takeIf { it.isNotEmpty() }?.let { message ->
                            LiquidNoticeBox(
                                message = message,
                                icon = Icons.Rounded.Info,
                                tint = colors.primaryText,
                                textColor = colors.primaryText,
                                fillColor = colors.subtleSurface,
                                borderColor = colors.hairline,
                            )
                        }
                    }
                }

                // Full-width submit button
                LiquidPrimaryButton(
                    text = if (isSubmittingLogin) "正在登录…" else "登录并保存账号",
                    onClick = { triggerSubmitLogin() },
                    enabled = canSubmitLogin,
                    loading = isSubmittingLogin,
                    fullWidth = true,
                    horizontalPadding = LiquidMetrics.buttonHorizontalPadding,
                )

                Text(
                    text = "仅支持中国大陆手机号，登录凭据仅保存在本机加密存储。",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.secondaryText,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp),
                )
            }
        }
    }

    if (showCaptcha) {
        CaptchaSheet(
            scheme = selectedEdition.scheme,
            host = selectedEdition.host,
            tencentAppId = PhoneLoginClient.TENCENT_CAPTCHA_APP_ID,
            onVerified = { ticket, randstr, hcaptchaToken ->
                showCaptcha = false
                launchSendSmsCode(
                    CaptchaToken(
                        ticket = ticket,
                        randstr = randstr,
                        hcaptchaToken = hcaptchaToken,
                    ),
                )
            },
            onDismiss = {
                showCaptcha = false
            },
        )
    }
}

@Composable
private fun MonospacedFieldBox(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    focused: Boolean,
    onFocusChanged: (Boolean) -> Unit,
    keyboardOptions: KeyboardOptions,
    keyboardActions: KeyboardActions,
    modifier: Modifier = Modifier,
) {
    val colors = LiquidTheme.colors
    val shape = RoundedCornerShape(LiquidMetrics.cornerRadiusControl)
    val borderColor = if (focused) colors.accent.copy(alpha = 0.65f) else colors.hairline
    val borderWidth = if (focused) 1.25.dp else 1.dp

    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        singleLine = true,
        textStyle = MaterialTheme.typography.bodyLarge.monospaced().copy(color = colors.primaryText),
        cursorBrush = SolidColor(colors.accent),
        keyboardOptions = keyboardOptions,
        keyboardActions = keyboardActions,
        modifier = modifier
            .clip(shape)
            .background(colors.subtleSurface)
            .border(width = borderWidth, color = borderColor, shape = shape)
            .onFocusChanged { onFocusChanged(it.isFocused) }
            .padding(horizontal = 14.dp, vertical = 13.dp),
        decorationBox = { innerTextField ->
            Box(contentAlignment = Alignment.CenterStart) {
                if (value.isEmpty()) {
                    Text(
                        text = placeholder,
                        style = MaterialTheme.typography.bodyLarge.monospaced(),
                        color = colors.tertiaryText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                innerTextField()
            }
        },
    )
}

private fun maskPhone(raw: String): String {
    val digits = PhoneLoginClient.cleanPhone(raw).filter { it in '0'..'9' }
    if (digits.length != 11) return digits
    return "${digits.take(3)}****${digits.takeLast(4)}"
}
