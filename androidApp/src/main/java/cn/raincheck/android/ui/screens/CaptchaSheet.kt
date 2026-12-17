package cn.raincheck.android.ui.screens

import android.annotation.SuppressLint
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.GppBad
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import cn.raincheck.android.ui.components.LiquidCanvas
import cn.raincheck.android.ui.components.LiquidCapsulePill
import cn.raincheck.android.ui.components.LiquidGlassCard
import cn.raincheck.android.ui.components.LiquidPrimaryButton
import cn.raincheck.android.ui.components.LiquidSecondaryButton
import cn.raincheck.android.ui.components.GlassControl
import cn.raincheck.android.ui.components.glassControl
import cn.raincheck.android.ui.theme.LiquidMetrics
import cn.raincheck.android.ui.theme.LiquidTheme
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONObject

private const val DEFAULT_TENCENT_CAPTCHA_APP_ID = "2091064951"
private const val CAPTCHA_JS_BRIDGE_NAME = "raincheckCaptcha"

internal class CaptchaJsBridge(
    private val onRawMessage: (String) -> Unit,
) {
    @JavascriptInterface
    fun postMessage(rawJson: String?) {
        if (!rawJson.isNullOrBlank()) {
            onRawMessage(rawJson)
        }
    }
}

private enum class CaptchaMode {
    TENCENT,
    HCAPTCHA_FALLBACK,
}

private sealed interface CaptchaLoadState {
    data object Loading : CaptchaLoadState
    data object Ready : CaptchaLoadState
    data class Failed(val message: String) : CaptchaLoadState
}

/**
 * Interactive security captcha modal for Phone SMS login:
 * Tencent TCaptcha primary flow + Rain Classroom hCaptcha fallback flow.
 * Mirrors iOS `CaptchaSheet.swift` behavior and monochrome Liquid Glass chrome.
 */
@Composable
fun CaptchaSheet(
    scheme: String,
    host: String,
    tencentAppId: String = DEFAULT_TENCENT_CAPTCHA_APP_ID,
    onVerified: (ticket: String, randstr: String, hcaptchaToken: String) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = LiquidTheme.colors
    val latestOnVerified by rememberUpdatedState(onVerified)
    val latestOnDismiss by rememberUpdatedState(onDismiss)

    var mode by remember { mutableStateOf(CaptchaMode.TENCENT) }
    var loadState by remember { mutableStateOf<CaptchaLoadState>(CaptchaLoadState.Loading) }
    var reloadNonce by remember { mutableIntStateOf(0) }
    var webViewRecreationKey by remember { mutableIntStateOf(0) }
    var needsWebViewRecreation by remember { mutableStateOf(false) }
    val didFinish = remember { AtomicBoolean(false) }

    val normalizedScheme = remember(scheme) {
        if (scheme.trim().equals("http", ignoreCase = true)) "http" else "https"
    }
    val normalizedHost = remember(host) {
        host.trim().ifEmpty { "www.yuketang.cn" }
    }

    fun finishWithToken(ticket: String, randstr: String, hcaptchaToken: String) {
        if (didFinish.compareAndSet(false, true)) {
            latestOnVerified(ticket, randstr, hcaptchaToken)
        }
    }

    fun finishWithCancel() {
        if (didFinish.compareAndSet(false, true)) {
            latestOnDismiss()
        }
    }

    fun retryCurrentMode() {
        loadState = CaptchaLoadState.Loading
        if (needsWebViewRecreation) {
            needsWebViewRecreation = false
            webViewRecreationKey += 1
        }
        reloadNonce += 1
    }

    fun switchMode(nextMode: CaptchaMode) {
        mode = nextMode
        loadState = CaptchaLoadState.Loading
        if (needsWebViewRecreation) {
            needsWebViewRecreation = false
            webViewRecreationKey += 1
        }
        reloadNonce += 1
    }

    Dialog(
        onDismissRequest = { finishWithCancel() },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = true,
            dismissOnClickOutside = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        LiquidCanvas(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding(),
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                // Inline modal header ("安全验证" + trailing "取消")
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp)
                        .padding(horizontal = LiquidMetrics.pageHorizontalPadding),
                ) {
                    Text(
                        text = "安全验证",
                        style = MaterialTheme.typography.titleMedium,
                        color = colors.primaryText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.align(Alignment.Center),
                    )
                    Text(
                        text = "取消",
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                        color = colors.primaryText,
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .glassControl(GlassControl.Secondary)
                            .clickable { finishWithCancel() }
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                    )
                }

                HorizontalDivider(
                    thickness = LiquidMetrics.hairlineWidth,
                    color = colors.hairline,
                )

                if (mode == CaptchaMode.HCAPTCHA_FALLBACK && loadState == CaptchaLoadState.Ready) {
                    CaptchaFallbackBanner(
                        onSwitchToTencent = { switchMode(CaptchaMode.TENCENT) },
                    )
                }

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentAlignment = Alignment.Center,
                ) {
                    key(webViewRecreationKey) {
                        CaptchaWebViewContainer(
                            scheme = normalizedScheme,
                            host = normalizedHost,
                            tencentAppId = tencentAppId,
                            mode = mode,
                            reloadNonce = reloadNonce,
                            visible = loadState !is CaptchaLoadState.Failed,
                            onCompleted = { ticket, randstr, hcaptchaToken ->
                                finishWithToken(ticket, randstr, hcaptchaToken)
                            },
                            onCancel = { finishWithCancel() },
                            onStateChange = { next ->
                                loadState = next
                            },
                            onRenderProcessTerminated = {
                                needsWebViewRecreation = true
                                loadState = CaptchaLoadState.Failed("验证页面进程已中断，请重新加载")
                            },
                        )
                    }

                    when (val state = loadState) {
                        CaptchaLoadState.Loading -> {
                            CaptchaLoadingCard(mode = mode)
                        }

                        CaptchaLoadState.Ready -> Unit

                        is CaptchaLoadState.Failed -> {
                            CaptchaErrorCard(
                                mode = mode,
                                message = state.message,
                                onRetry = { retryCurrentMode() },
                                onSwitchMode = {
                                    switchMode(
                                        if (mode == CaptchaMode.TENCENT) {
                                            CaptchaMode.HCAPTCHA_FALLBACK
                                        } else {
                                            CaptchaMode.TENCENT
                                        },
                                    )
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CaptchaFallbackBanner(
    onSwitchToTencent: () -> Unit,
) {
    val colors = LiquidTheme.colors
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(colors.elevatedSurface)
                .padding(horizontal = LiquidMetrics.pageHorizontalPadding, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "完成验证后将自动发送短信验证码",
                style = MaterialTheme.typography.bodySmall,
                color = colors.secondaryText,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            LiquidCapsulePill(
                text = "切回默认验证",
                foregroundColor = colors.accent,
                fillColor = colors.accentFill,
                borderColor = colors.accentBorder,
                minWidth = 104.dp,
                minHeight = 34.dp,
                horizontalPadding = 14.dp,
                verticalPadding = 7.dp,
                onClick = onSwitchToTencent,
            )
        }
        HorizontalDivider(
            thickness = LiquidMetrics.hairlineWidth,
            color = colors.hairline,
        )
    }
}

@Composable
private fun CaptchaLoadingCard(mode: CaptchaMode) {
    val colors = LiquidTheme.colors
    LiquidGlassCard(
        modifier = Modifier.widthIn(min = 220.dp),
        contentPadding = PaddingValues(horizontal = 28.dp, vertical = 22.dp),
    ) {
        Column(
            modifier = Modifier.align(Alignment.CenterHorizontally),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            CircularProgressIndicator(
                modifier = Modifier.size(28.dp),
                strokeWidth = 2.5.dp,
                color = colors.accent,
            )
            Text(
                text = if (mode == CaptchaMode.TENCENT) "正在加载安全验证…" else "正在加载备用验证…",
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                color = colors.secondaryText,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun CaptchaErrorCard(
    mode: CaptchaMode,
    message: String,
    onRetry: () -> Unit,
    onSwitchMode: () -> Unit,
) {
    val colors = LiquidTheme.colors
    LiquidGlassCard(
        modifier = Modifier
            .padding(horizontal = LiquidMetrics.pageHorizontalPadding)
            .widthIn(max = 350.dp)
            .fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(56.dp)
                    .clip(CircleShape)
                    .background(colors.subtleSurface)
                    .border(
                        width = LiquidMetrics.hairlineWidth,
                        color = colors.hairline,
                        shape = CircleShape,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.GppBad,
                    contentDescription = null,
                    tint = colors.secondaryText,
                    modifier = Modifier.size(24.dp),
                )
            }

            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = "安全验证暂不可用",
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.primaryText,
                    textAlign = TextAlign.Center,
                )
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.secondaryText,
                    textAlign = TextAlign.Center,
                )
            }

            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                LiquidPrimaryButton(
                    text = "重新加载",
                    icon = Icons.Rounded.Refresh,
                    fullWidth = true,
                    onClick = onRetry,
                )
                LiquidSecondaryButton(
                    text = if (mode == CaptchaMode.TENCENT) "使用备用验证" else "切回腾讯安全验证",
                    fullWidth = true,
                    onClick = onSwitchMode,
                )
            }
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun CaptchaWebViewContainer(
    scheme: String,
    host: String,
    tencentAppId: String,
    mode: CaptchaMode,
    reloadNonce: Int,
    visible: Boolean,
    onCompleted: (ticket: String, randstr: String, hcaptchaToken: String) -> Unit,
    onCancel: () -> Unit,
    onStateChange: (CaptchaLoadState) -> Unit,
    onRenderProcessTerminated: () -> Unit,
) {
    val controller = remember {
        CaptchaWebViewController(
            onCompleted = onCompleted,
            onCancel = onCancel,
            onStateChange = onStateChange,
            onRenderProcessTerminated = onRenderProcessTerminated,
        )
    }
    controller.updateCallbacks(
        onCompleted = onCompleted,
        onCancel = onCancel,
        onStateChange = onStateChange,
        onRenderProcessTerminated = onRenderProcessTerminated,
    )

    var webViewRef by remember { mutableStateOf<WebView?>(null) }

    DisposableEffect(Unit) {
        onDispose {
            controller.detach()
            webViewRef?.let { view ->
                runCatching {
                    view.stopLoading()
                    view.removeJavascriptInterface(CAPTCHA_JS_BRIDGE_NAME)
                    view.webViewClient = WebViewClient()
                    view.webChromeClient = null
                    view.loadUrl("about:blank")
                    view.clearFormData()
                    view.clearHistory()
                    view.clearCache(true)
                    view.removeAllViews()
                    view.destroy()
                }
            }
            webViewRef = null
        }
    }

    AndroidView(
        factory = { context ->
            WebView(context).apply {
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
                setBackgroundColor(android.graphics.Color.TRANSPARENT)
                settings.apply {
                    javaScriptEnabled = true
                    domStorageEnabled = true
                    cacheMode = WebSettings.LOAD_NO_CACHE
                    allowFileAccess = false
                    allowContentAccess = false
                    setSupportMultipleWindows(false)
                    builtInZoomControls = false
                    displayZoomControls = false
                    mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                }
                CookieManager.getInstance().setAcceptCookie(true)
                addJavascriptInterface(controller.jsBridge, CAPTCHA_JS_BRIDGE_NAME)
                webViewClient = controller.webViewClient
                webChromeClient = WebChromeClient()
                webViewRef = this
                controller.loadIfNeeded(
                    webView = this,
                    scheme = scheme,
                    host = host,
                    tencentAppId = tencentAppId,
                    mode = mode,
                    reloadNonce = reloadNonce,
                )
            }
        },
        update = { view ->
            controller.loadIfNeeded(
                webView = view,
                scheme = scheme,
                host = host,
                tencentAppId = tencentAppId,
                mode = mode,
                reloadNonce = reloadNonce,
            )
        },
        modifier = Modifier
            .fillMaxSize()
            .alpha(if (visible) 1f else 0f),
    )
}

private class CaptchaWebViewController(
    private var onCompleted: (ticket: String, randstr: String, hcaptchaToken: String) -> Unit,
    private var onCancel: () -> Unit,
    private var onStateChange: (CaptchaLoadState) -> Unit,
    private var onRenderProcessTerminated: () -> Unit,
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val detached = AtomicBoolean(false)
    private val delivered = AtomicBoolean(false)

    @Volatile
    private var activeGeneration: Int = 0

    @Volatile
    private var activeMode: CaptchaMode = CaptchaMode.TENCENT

    private var lastLoadedKey: String? = null
    private var hasMainFrameError: Boolean = false

    fun updateCallbacks(
        onCompleted: (ticket: String, randstr: String, hcaptchaToken: String) -> Unit,
        onCancel: () -> Unit,
        onStateChange: (CaptchaLoadState) -> Unit,
        onRenderProcessTerminated: () -> Unit,
    ) {
        this.onCompleted = onCompleted
        this.onCancel = onCancel
        this.onStateChange = onStateChange
        this.onRenderProcessTerminated = onRenderProcessTerminated
    }

    fun detach() {
        detached.set(true)
        mainHandler.removeCallbacksAndMessages(null)
    }

    fun loadIfNeeded(
        webView: WebView,
        scheme: String,
        host: String,
        tencentAppId: String,
        mode: CaptchaMode,
        reloadNonce: Int,
    ) {
        if (detached.get()) return
        val loadKey = "$scheme|$host|$tencentAppId|${mode.name}|$reloadNonce"
        if (loadKey == lastLoadedKey) return

        lastLoadedKey = loadKey
        activeMode = mode
        activeGeneration += 1
        hasMainFrameError = false
        delivered.set(false)

        webView.stopLoading()

        when (mode) {
            CaptchaMode.TENCENT -> {
                val html = buildTencentCaptchaHtml(
                    appId = tencentAppId,
                    generation = activeGeneration,
                )
                val baseUrl = "$scheme://$host/web"
                webView.loadDataWithBaseURL(baseUrl, html, "text/html", "UTF-8", null)
            }

            CaptchaMode.HCAPTCHA_FALLBACK -> {
                val targetUrl = "$scheme://$host/authorize/hcaptcha_app?lang=zh-cn"
                webView.loadUrl(targetUrl)
            }
        }
    }

    val jsBridge: CaptchaJsBridge = CaptchaJsBridge { rawJson ->
        if (detached.get()) return@CaptchaJsBridge
        mainHandler.post {
            handleScriptPayload(rawJson)
        }
    }

    val webViewClient: WebViewClient = object : WebViewClient() {
        override fun onPageFinished(view: WebView?, url: String?) {
            if (detached.get() || delivered.get() || hasMainFrameError) return
            if (activeMode == CaptchaMode.HCAPTCHA_FALLBACK && view != null) {
                val script = buildHcaptchaObserverScript(activeGeneration)
                view.evaluateJavascript(script, null)
                onStateChange(CaptchaLoadState.Ready)
            }
        }

        override fun onReceivedError(
            view: WebView?,
            request: WebResourceRequest?,
            error: WebResourceError?,
        ) {
            if (detached.get() || delivered.get()) return
            if (request?.isForMainFrame != true) return
            hasMainFrameError = true
            val desc = error?.description?.toString()?.trim().orEmpty()
            val detail = desc.ifEmpty { "错误码 ${error?.errorCode ?: -1}" }
            onStateChange(CaptchaLoadState.Failed("网络异常，无法加载安全验证（$detail）"))
        }

        override fun onReceivedHttpError(
            view: WebView?,
            request: WebResourceRequest?,
            errorResponse: WebResourceResponse?,
        ) {
            if (detached.get() || delivered.get()) return
            if (request?.isForMainFrame != true) return
            if (activeMode != CaptchaMode.HCAPTCHA_FALLBACK) return
            val status = errorResponse?.statusCode ?: return
            if (status >= 400) {
                hasMainFrameError = true
                onStateChange(CaptchaLoadState.Failed("网络异常，无法加载安全验证（HTTP $status）"))
            }
        }

        override fun onRenderProcessGone(
            view: WebView?,
            detail: RenderProcessGoneDetail?,
        ): Boolean {
            hasMainFrameError = true
            if (!detached.get() && !delivered.get()) {
                mainHandler.post {
                    if (!detached.get() && !delivered.get()) {
                        onRenderProcessTerminated()
                    }
                }
            }
            return true
        }
    }

    private fun handleScriptPayload(rawJson: String) {
        if (detached.get()) return
        val obj = runCatching { JSONObject(rawJson) }.getOrNull() ?: return
        val payloadGen = obj.optInt("generation", activeGeneration)
        if (payloadGen != activeGeneration) return

        val event = obj.optString("event", "").trim()
        val ticket = obj.optString("ticket", "").trim()
        val randstr = obj.optString("randstr", "").trim()
        val hcaptchaToken = obj.optString("hcaptchaToken", "").trim()
        val detail = obj.optString("message", "").trim()

        when (event) {
            "ready" -> {
                if (!hasMainFrameError && !delivered.get()) {
                    onStateChange(CaptchaLoadState.Ready)
                }
            }

            "success" -> {
                if (ticket.isEmpty() && hcaptchaToken.isEmpty()) {
                    onStateChange(CaptchaLoadState.Failed("未获取到有效的验证凭据，请重试"))
                    return
                }
                if (delivered.compareAndSet(false, true)) {
                    onCompleted(ticket, randstr, hcaptchaToken)
                }
            }

            "cancel" -> {
                if (delivered.compareAndSet(false, true)) {
                    onCancel()
                }
            }

            "error" -> {
                if (!delivered.get()) {
                    onStateChange(
                        CaptchaLoadState.Failed(
                            detail.ifEmpty { "安全验证加载失败，请重试" },
                        ),
                    )
                }
            }
        }
    }

    companion object {
        private fun buildTencentCaptchaHtml(appId: String, generation: Int): String {
            val safeAppId = appId
                .filter { it in '0'..'9' || it in 'a'..'z' || it in 'A'..'Z' }
                .ifEmpty { DEFAULT_TENCENT_CAPTCHA_APP_ID }
            return """
<!DOCTYPE html>
<html lang="zh-CN">
<head>
  <meta charset="utf-8" />
  <meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=1.0, user-scalable=no" />
  <style>
    * {
      -webkit-user-select: none;
      user-select: none;
      box-sizing: border-box;
    }
    html, body {
      width: 100%;
      height: 100%;
      margin: 0;
      padding: 0;
      background: transparent;
      overflow: hidden;
    }
  </style>
  <script>
    (function () {
      var finished = false;
      var readySent = false;
      var watchdog = null;
      var gen = $generation;

      function post(payload) {
        payload.generation = gen;
        if (window.$CAPTCHA_JS_BRIDGE_NAME && typeof window.$CAPTCHA_JS_BRIDGE_NAME.postMessage === 'function') {
          window.$CAPTCHA_JS_BRIDGE_NAME.postMessage(JSON.stringify(payload));
        }
      }

      function clearWatchdog() {
        if (watchdog !== null) {
          clearTimeout(watchdog);
          watchdog = null;
        }
      }

      function notifyReady() {
        if (readySent || finished) { return; }
        readySent = true;
        clearWatchdog();
        post({
          event: 'ready',
          ticket: '',
          randstr: '',
          hcaptchaToken: '',
          message: ''
        });
      }

      window.__raincheckScriptError = function (msg) {
        if (finished) { return; }
        clearWatchdog();
        post({
          event: 'error',
          ticket: '',
          randstr: '',
          hcaptchaToken: '',
          message: msg || '安全验证脚本加载失败，请重试或切换备用验证'
        });
      };

      window.__raincheckStartCaptcha = function () {
        if (finished) { return; }
        if (typeof window.TencentCaptcha !== 'function') {
          window.__raincheckScriptError('未能加载腾讯安全验证组件，请重试或切换备用验证');
          return;
        }
        try {
          var captcha = new window.TencentCaptcha('$safeAppId', function (res) {
            if (finished) { return; }
            clearWatchdog();
            if (res && res.ret === 0 && res.ticket) {
              finished = true;
              post({
                event: 'success',
                ticket: String(res.ticket || ''),
                randstr: String(res.randstr || ''),
                hcaptchaToken: '',
                message: ''
              });
            } else if (res && res.ret === 2) {
              finished = true;
              post({
                event: 'cancel',
                ticket: '',
                randstr: '',
                hcaptchaToken: '',
                message: ''
              });
            } else {
              var detail = (res && (res.errorMessage || res.msg))
                ? String(res.errorMessage || res.msg)
                : '安全验证未通过，请重试';
              post({
                event: 'error',
                ticket: '',
                randstr: '',
                hcaptchaToken: '',
                message: detail
              });
            }
          }, {
            ready: function () {
              notifyReady();
            }
          });
          captcha.show();
          setTimeout(function () {
            notifyReady();
          }, 1200);
        } catch (err) {
          window.__raincheckScriptError('安全验证初始化失败，请重试或切换备用验证');
        }
      };

      watchdog = setTimeout(function () {
        if (!readySent && !finished) {
          window.__raincheckScriptError('安全验证加载超时，请重试或切换备用验证');
        }
      }, 15000);
    })();
  </script>
  <script src="https://turing.captcha.qcloud.com/TCaptcha.js" async onload="window.__raincheckStartCaptcha()" onerror="window.__raincheckScriptError('安全验证脚本加载失败，请重试或切换备用验证')"></script>
</head>
<body></body>
</html>
            """.trimIndent()
        }

        private fun buildHcaptchaObserverScript(generation: Int): String {
            return """
(function () {
  if (window.__raincheckHcaptchaGen === $generation) { return; }
  window.__raincheckHcaptchaGen = $generation;
  if (window.__raincheckHcaptchaTimer) {
    clearInterval(window.__raincheckHcaptchaTimer);
  }
  var delivered = false;
  function postToken(token) {
    if (delivered || !token) { return; }
    delivered = true;
    if (window.$CAPTCHA_JS_BRIDGE_NAME && typeof window.$CAPTCHA_JS_BRIDGE_NAME.postMessage === 'function') {
      window.$CAPTCHA_JS_BRIDGE_NAME.postMessage(JSON.stringify({
        generation: $generation,
        event: 'success',
        ticket: '',
        randstr: '',
        hcaptchaToken: String(token),
        message: ''
      }));
    }
  }
  function readToken() {
    try {
      if (window.hcaptcha && typeof window.hcaptcha.getResponse === 'function') {
        var direct = window.hcaptcha.getResponse();
        if (direct && String(direct).trim().length > 0) {
          return String(direct).trim();
        }
      }
    } catch (e) {}
    var field = document.querySelector('textarea[name="h-captcha-response"], input[name="h-captcha-response"]');
    if (field && field.value && String(field.value).trim().length > 0) {
      return String(field.value).trim();
    }
    return '';
  }
  window.__raincheckHcaptchaTimer = setInterval(function () {
    if (delivered) {
      clearInterval(window.__raincheckHcaptchaTimer);
      return;
    }
    var token = readToken();
    if (token) {
      clearInterval(window.__raincheckHcaptchaTimer);
      postToken(token);
    }
  }, 350);
  window.addEventListener('pagehide', function () {
    if (window.__raincheckHcaptchaTimer) {
      clearInterval(window.__raincheckHcaptchaTimer);
    }
  });
})();
            """.trimIndent()
        }
    }
}
