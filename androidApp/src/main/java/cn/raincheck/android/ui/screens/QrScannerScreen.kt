package cn.raincheck.android.ui.screens

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.util.Size as AndroidSize
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.ZoomState
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.FlashOff
import androidx.compose.material.icons.rounded.FlashOn
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.NoPhotography
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.Observer
import androidx.lifecycle.compose.LocalLifecycleOwner
import cn.raincheck.android.ui.components.LiquidCanvas
import cn.raincheck.android.ui.components.LiquidEmptyState
import cn.raincheck.android.ui.components.LiquidPrimaryButton
import cn.raincheck.android.ui.components.LiquidSecondaryButton
import cn.raincheck.android.ui.components.LiquidSegmentedControl
import cn.raincheck.android.ui.components.LiquidSelectionPillTone
import cn.raincheck.android.ui.components.LiquidToastPill
import cn.raincheck.android.ui.components.GlassControl
import cn.raincheck.android.ui.components.glassControl
import cn.raincheck.android.ui.theme.LiquidMetrics
import cn.raincheck.android.ui.theme.LiquidTheme
import cn.raincheck.android.ui.theme.tabular
import cn.raincheck.android.util.QrImageDecoder
import cn.raincheck.android.viewmodel.RainCheckUiState
import cn.raincheck.android.viewmodel.RainCheckViewModel
import cn.raincheck.core.ContinuousScanDeduplicator
import cn.raincheck.core.ScannerOverlayNotification
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.GlobalHistogramBinarizer
import com.google.zxing.common.HybridBinarizer
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 全屏持续扫码签到界面（CameraX + 纯 ZXing Core，零 GMS 依赖，与 iOS `CameraScannerSheet.swift` 100% 对齐）。
 *
 * 特点：
 * - 扫码后留在扫码页持续识别动态码；配合 [ContinuousScanDeduplicator] 保证同码静默、变码零等待；
 * - 顶部持续会话 HUD、实时签到进度卡与可交互悬浮结果通知（成功标签流式胶囊 + 待重试摘要）；
 * - 双指捏合缩放、快捷倍率胶囊、点击对焦光圈、手电筒与相册离线二维码解码。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun QrScannerScreen(
    state: RainCheckUiState,
    vm: RainCheckViewModel,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val colors = LiquidTheme.colors

    BackHandler {
        vm.closeScanner(openManualPaste = false)
    }

    val deduplicator = remember { ContinuousScanDeduplicator() }
    DisposableEffect(Unit) {
        deduplicator.reset()
        onDispose {
            deduplicator.reset()
        }
    }

    val currentIsCheckingIn by rememberUpdatedState(state.isCheckingIn)

    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED,
        )
    }
    var permissionRequested by remember { mutableStateOf(false) }
    var cameraUnavailableMessage by remember { mutableStateOf<String?>(null) }

    var isDecodingPhoto by remember { mutableStateOf(false) }
    var localToastMessage by remember { mutableStateOf<String?>(null) }
    var localToastToken by remember { mutableLongStateOf(0L) }

    val showLocalToast: (String) -> Unit = { message ->
        localToastMessage = message
        localToastToken += 1L
    }

    LaunchedEffect(localToastToken) {
        if (localToastToken == 0L || localToastMessage == null) return@LaunchedEffect
        delay(2_500L)
        localToastMessage = null
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        hasCameraPermission = granted
        permissionRequested = true
        if (granted) {
            cameraUnavailableMessage = null
        }
    }

    LaunchedEffect(Unit) {
        if (!hasCameraPermission && !permissionRequested) {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    // 返回前景时自动同步相机权限状态（例如从系统设置授权后返回）
    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                    PackageManager.PERMISSION_GRANTED
                if (granted != hasCameraPermission) {
                    hasCameraPermission = granted
                    if (granted) {
                        cameraUnavailableMessage = null
                    }
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia(),
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        localToastMessage = null
        scope.launch {
            isDecodingPhoto = true
            val decoded = try {
                QrImageDecoder.decodeFromUri(context, uri)
            } finally {
                isDecodingPhoto = false
            }

            if (decoded.isNullOrBlank()) {
                showLocalToast("未在所选图片中识别到二维码")
            } else if (currentIsCheckingIn) {
                showLocalToast("正在签到中，请稍候完成后再试")
            } else {
                deduplicator.recordManualDelivery(decoded, SystemClock.elapsedRealtimeNanos())
                performLightImpactHaptic(view)
                vm.handleContinuousScannerQr(decoded)
            }
        }
    }

    val launchPhotoPicker: () -> Unit = {
        if (!isDecodingPhoto) {
            runCatching {
                photoPickerLauncher.launch(
                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                )
            }.onFailure {
                showLocalToast("无法打开系统相册")
            }
        }
    }

    val usesDarkChrome = hasCameraPermission && cameraUnavailableMessage == null

    Box(modifier = modifier.fillMaxSize()) {
        when {
            usesDarkChrome -> {
                LiveCameraScannerContent(
                    state = state,
                    isDecodingPhoto = isDecodingPhoto,
                    onLiveQrCandidate = { code ->
                        val nowNanos = SystemClock.elapsedRealtimeNanos()
                        if (deduplicator.shouldDeliverLiveScan(code, now = nowNanos, isBusy = currentIsCheckingIn)) {
                            performLightImpactHaptic(view)
                            vm.handleContinuousScannerQr(code)
                        }
                    },
                    onCameraUnavailable = { reason ->
                        cameraUnavailableMessage = reason
                    },
                    onPickPhoto = launchPhotoPicker,
                    onClose = { vm.closeScanner(openManualPaste = false) },
                    onManualPaste = { vm.closeScanner(openManualPaste = true) },
                )
            }

            !hasCameraPermission -> {
                val activity = remember(context) { context.findActivity() }
                val canRequestAgain = !permissionRequested || (
                    activity != null && ActivityCompat.shouldShowRequestPermissionRationale(
                        activity,
                        Manifest.permission.CAMERA,
                    )
                )
                ScannerFallbackView(
                    icon = Icons.Rounded.CameraAlt,
                    title = "需要相机权限",
                    message = "请在系统设置中允许访问相机，或直接从相册选择二维码图片、粘贴链接。",
                    showPermissionOrSettingsButton = true,
                    canRequestPermissionDirectly = canRequestAgain,
                    isDecodingPhoto = isDecodingPhoto,
                    onRequestPermission = { permissionLauncher.launch(Manifest.permission.CAMERA) },
                    onOpenSettings = {
                        val intent = Intent(
                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.fromParts("package", context.packageName, null),
                        )
                        runCatching { context.startActivity(intent) }
                    },
                    onPickPhoto = launchPhotoPicker,
                    onManualPaste = { vm.closeScanner(openManualPaste = true) },
                    onClose = { vm.closeScanner(openManualPaste = false) },
                )
            }

            else -> {
                ScannerFallbackView(
                    icon = Icons.Rounded.NoPhotography,
                    title = "相机不可用",
                    message = cameraUnavailableMessage ?: "当前设备没有可用摄像头，可从相册选择二维码图片或改用粘贴链接。",
                    showPermissionOrSettingsButton = false,
                    canRequestPermissionDirectly = false,
                    isDecodingPhoto = isDecodingPhoto,
                    onRequestPermission = {},
                    onOpenSettings = {},
                    onPickPhoto = launchPhotoPicker,
                    onManualPaste = { vm.closeScanner(openManualPaste = true) },
                    onClose = { vm.closeScanner(openManualPaste = false) },
                )
            }
        }

        // 顶部悬浮持续会话 HUD + 图片解码/轻提示层
        Column(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(
                    top = 72.dp,
                    start = LiquidMetrics.pageHorizontalPadding,
                    end = LiquidMetrics.pageHorizontalPadding,
                ),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            ScannerSessionOverlayHud(
                state = state,
                usesDarkChrome = usesDarkChrome,
                onTapStatusPill = vm::presentScannerSessionStatusNotification,
                onCancelCheckIn = vm::cancelCheckIn,
                onDismissNotification = { expectedId -> vm.dismissScannerOverlayNotification(expectedId) },
            )

            AnimatedVisibility(
                visible = isDecodingPhoto,
                enter = fadeIn(tween(180)) + scaleIn(initialScale = 0.96f, animationSpec = tween(180)),
                exit = fadeOut(tween(180)) + scaleOut(targetScale = 0.96f, animationSpec = tween(180)),
            ) {
                Row(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(if (usesDarkChrome) colors.darkChromeGlassCapsule else colors.glassCapsuleSurface)
                        .border(
                            width = LiquidMetrics.hairlineWidth,
                            color = if (usesDarkChrome) colors.darkChromeBorder else colors.hairline,
                            shape = CircleShape,
                        )
                        .padding(horizontal = 18.dp, vertical = 11.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = if (usesDarkChrome) Color.White else colors.primaryText,
                    )
                    Text(
                        text = "正在识别二维码…",
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                        color = if (usesDarkChrome) Color.White else colors.primaryText,
                    )
                }
            }

            AnimatedVisibility(
                visible = !isDecodingPhoto && localToastMessage != null,
                enter = fadeIn(tween(200)) + slideInVertically(tween(200)) { -it / 2 },
                exit = fadeOut(tween(180)) + slideOutVertically(tween(180)) { -it / 2 },
            ) {
                localToastMessage?.let { message ->
                    LiquidToastPill(
                        message = message,
                        darkChrome = usesDarkChrome,
                    )
                }
            }
        }
    }
}

private data class FocusIndicatorState(
    val id: Long,
    val offset: Offset,
)

@Composable
private fun LiveCameraScannerContent(
    state: RainCheckUiState,
    isDecodingPhoto: Boolean,
    onLiveQrCandidate: (String) -> Unit,
    onCameraUnavailable: (String) -> Unit,
    onPickPhoto: () -> Unit,
    onClose: () -> Unit,
    onManualPaste: () -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val colors = LiquidTheme.colors

    var boundCamera by remember { mutableStateOf<Camera?>(null) }
    var hasFlash by remember { mutableStateOf(false) }
    var torchEnabled by remember { mutableStateOf(false) }

    var minZoomRatio by remember { mutableFloatStateOf(1f) }
    var maxZoomRatio by remember { mutableFloatStateOf(1f) }
    var currentZoomRatio by remember { mutableFloatStateOf(1f) }
    var isPinchingZoom by remember { mutableStateOf(false) }
    var pinchIdleToken by remember { mutableIntStateOf(0) }

    var focusIndicator by remember { mutableStateOf<FocusIndicatorState?>(null) }
    var focusSeq by remember { mutableLongStateOf(0L) }

    val previewView = remember {
        PreviewView(context).apply {
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            scaleType = PreviewView.ScaleType.FILL_CENTER
        }
    }

    val currentCamera by rememberUpdatedState(boundCamera)
    val currentMinZoom by rememberUpdatedState(minZoomRatio)
    val currentMaxZoom by rememberUpdatedState(maxZoomRatio)
    val currentZoom by rememberUpdatedState(currentZoomRatio)

    // 同步 CameraX 缩放边界与实时倍率
    DisposableEffect(boundCamera, lifecycleOwner) {
        val camera = boundCamera
        if (camera == null) {
            onDispose {}
        } else {
            val zoomObserver = Observer<ZoomState> { zoomState ->
                val lower = max(1f, zoomState.minZoomRatio)
                val upper = min(max(zoomState.maxZoomRatio, lower), 10f)
                minZoomRatio = lower
                maxZoomRatio = upper
                currentZoomRatio = zoomState.zoomRatio.coerceIn(lower, upper)
            }
            camera.cameraInfo.zoomState.observe(lifecycleOwner, zoomObserver)
            onDispose {
                camera.cameraInfo.zoomState.removeObserver(zoomObserver)
                runCatching { camera.cameraControl.enableTorch(false) }
            }
        }
    }

    LaunchedEffect(pinchIdleToken) {
        if (pinchIdleToken == 0) return@LaunchedEffect
        delay(350L)
        isPinchingZoom = false
    }

    LaunchedEffect(focusIndicator?.id) {
        val active = focusIndicator ?: return@LaunchedEffect
        delay(1_250L)
        if (focusIndicator?.id == active.id) {
            focusIndicator = null
        }
    }

    val canZoom = maxZoomRatio > minZoomRatio + 0.05f
    val availableZoomPresets = remember(canZoom, minZoomRatio, maxZoomRatio) {
        if (!canZoom) {
            emptyList()
        } else {
            val filtered = listOf(1f, 2f, 3f, 5f).filter {
                it >= minZoomRatio - 0.01f && it <= maxZoomRatio + 0.01f
            }
            filtered.ifEmpty { listOf(minZoomRatio) }
        }
    }
    val matchedZoomPreset = availableZoomPresets.firstOrNull { abs(it - currentZoomRatio) < 0.08f }
    val shouldShowLiveZoomBadge = canZoom && (isPinchingZoom || matchedZoomPreset == null)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black),
    ) {
        CameraXContinuousPreview(
            previewView = previewView,
            onQrCandidate = onLiveQrCandidate,
            onCameraBound = { camera ->
                boundCamera = camera
                hasFlash = camera.cameraInfo.hasFlashUnit()
                torchEnabled = false
            },
            onUnavailable = onCameraUnavailable,
            modifier = Modifier.fillMaxSize(),
        )

        // 透明手势承接层：确保点击对焦与双指捏合缩放稳定触发且不与 PreviewView 触摸分发冲突
        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    detectTapGestures(
                        onTap = { tapOffset ->
                            val camera = currentCamera ?: return@detectTapGestures
                            val point = previewView.meteringPointFactory.createPoint(tapOffset.x, tapOffset.y)
                            val action = FocusMeteringAction.Builder(
                                point,
                                FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE,
                            )
                                .setAutoCancelDuration(3, TimeUnit.SECONDS)
                                .build()
                            runCatching { camera.cameraControl.startFocusAndMetering(action) }
                            focusSeq += 1L
                            focusIndicator = FocusIndicatorState(id = focusSeq, offset = tapOffset)
                        },
                    )
                }
                .pointerInput(Unit) {
                    detectTransformGestures { _, _, zoom, _ ->
                        val minZ = currentMinZoom
                        val maxZ = currentMaxZoom
                        if (maxZ > minZ + 0.05f && zoom.isFinite() && zoom > 0f && abs(zoom - 1f) > 0.002f) {
                            isPinchingZoom = true
                            pinchIdleToken += 1
                            val next = (currentZoom * zoom).coerceIn(minZ, maxZ)
                            currentZoomRatio = next
                            currentCamera?.cameraControl?.setZoomRatio(next)
                        }
                    }
                },
        )

        focusIndicator?.let { indicator ->
            FocusReticleView(indicator = indicator)
        }

        ScanningViewfinder()

        // 顶部控制栏：关闭 / 相册 / 手电筒
        Row(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = LiquidMetrics.pageHorizontalPadding, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            DarkGlassCircleButton(
                icon = Icons.Rounded.Close,
                contentDescription = "关闭扫码",
                tint = Color.White,
                onClick = onClose,
            )

            Spacer(modifier = Modifier.weight(1f))

            Row(
                modifier = Modifier
                    .defaultMinSize(minWidth = 102.dp, minHeight = 44.dp)
                    .alpha(if (isDecodingPhoto) 0.5f else 1f)
                    .clip(CircleShape)
                    .background(colors.darkChromeGlassCapsule)
                    .border(width = LiquidMetrics.hairlineWidth, color = colors.darkChromeBorder, shape = CircleShape)
                    .clickable(
                        enabled = !isDecodingPhoto,
                        role = Role.Button,
                        onClick = onPickPhoto,
                    )
                    .padding(horizontal = 20.dp)
                    .semantics { contentDescription = "从相册选择二维码图片" },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.PhotoLibrary,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = "相册",
                    style = MaterialTheme.typography.titleSmall,
                    color = Color.White,
                    maxLines = 1,
                )
            }

            if (hasFlash) {
                DarkGlassCircleButton(
                    icon = if (torchEnabled) Icons.Rounded.FlashOn else Icons.Rounded.FlashOff,
                    contentDescription = if (torchEnabled) "关闭手电筒" else "打开手电筒",
                    tint = if (torchEnabled) colors.accent else Color.White,
                    onClick = {
                        val next = !torchEnabled
                        torchEnabled = next
                        runCatching { boundCamera?.cameraControl?.enableTorch(next) }
                    },
                )
            }
        }

        // 底部缩放栏、实时状态提示胶囊与粘贴链接按钮
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(
                    start = LiquidMetrics.pageHorizontalPadding,
                    end = LiquidMetrics.pageHorizontalPadding,
                    bottom = 34.dp,
                ),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (canZoom && availableZoomPresets.isNotEmpty()) {
                ZoomControlBar(
                    currentZoomRatio = currentZoomRatio,
                    presets = availableZoomPresets,
                    matchedPreset = matchedZoomPreset,
                    showLiveBadge = shouldShowLiveZoomBadge,
                    onSelectPreset = { preset ->
                        val clamped = preset.coerceIn(minZoomRatio, maxZoomRatio)
                        isPinchingZoom = false
                        currentZoomRatio = clamped
                        boundCamera?.cameraControl?.setZoomRatio(clamped)
                    },
                )
            }

            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                ScannerBottomHintPill(state = state)

                LiquidSecondaryButton(
                    text = "粘贴链接",
                    icon = Icons.Rounded.ContentPaste,
                    minWidth = 188.dp,
                    darkChrome = true,
                    onClick = onManualPaste,
                )
            }
        }
    }
}

@Composable
private fun DarkGlassCircleButton(
    icon: ImageVector,
    contentDescription: String,
    tint: Color,
    onClick: () -> Unit,
) {
    val colors = LiquidTheme.colors
    Box(
        modifier = Modifier
            .size(48.dp)
            .glassControl(GlassControl.Camera)
            .border(width = LiquidMetrics.hairlineWidth, color = colors.darkChromeBorder, shape = CircleShape)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { this.contentDescription = contentDescription },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = tint,
            modifier = Modifier.size(20.dp),
        )
    }
}

@Composable
private fun ZoomControlBar(
    currentZoomRatio: Float,
    presets: List<Float>,
    matchedPreset: Float?,
    showLiveBadge: Boolean,
    onSelectPreset: (Float) -> Unit,
) {
    val colors = LiquidTheme.colors
    val barWidth = (presets.size * 56 + 16).dp

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        AnimatedVisibility(
            visible = showLiveBadge,
            enter = fadeIn(tween(180)) + scaleIn(initialScale = 0.92f, animationSpec = tween(180)),
            exit = fadeOut(tween(180)) + scaleOut(targetScale = 0.92f, animationSpec = tween(180)),
        ) {
            val liveText = formatZoomLabel(currentZoomRatio, alwaysShowDecimal = true)
            Text(
                text = liveText,
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold).tabular(),
                color = Color.White,
                modifier = Modifier
                    .clip(CircleShape)
                    .background(colors.darkChromeTrack)
                    .border(
                        width = LiquidMetrics.hairlineWidth,
                        color = Color.White.copy(alpha = 0.22f),
                        shape = CircleShape,
                    )
                    .padding(horizontal = 14.dp, vertical = 6.dp)
                    .semantics { contentDescription = "当前缩放倍率 $liveText" },
            )
        }

        LiquidSegmentedControl(
            options = presets,
            selected = matchedPreset,
            labelOf = { formatZoomLabel(it, alwaysShowDecimal = false) },
            onSelect = onSelectPreset,
            tone = LiquidSelectionPillTone.DarkOverlay,
            modifier = Modifier.width(barWidth),
        )
    }
}

@Composable
private fun ScannerBottomHintPill(state: RainCheckUiState) {
    val colors = LiquidTheme.colors
    val total = state.scannerSessionTotalCount
    val remaining = state.scannerSessionRemainingCount
    val hintText = when {
        total > 0 && remaining == 0 ->
            "本轮 $total 个账号已全部成功，点左上角关闭"
        total > 0 && state.dryRun ->
            "对准二维码 · 演练剩余 $remaining/$total 个账号"
        total > 0 ->
            "对准签到二维码 · 剩余 $remaining/$total 个账号待签"
        else ->
            "将雨课堂签到二维码置于框内"
    }

    Text(
        text = hintText,
        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium).tabular(),
        color = Color.White,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier
            .clip(CircleShape)
            .background(colors.darkChromeGlassCapsule)
            .border(width = LiquidMetrics.hairlineWidth, color = colors.darkChromeBorder, shape = CircleShape)
            .padding(horizontal = 18.dp, vertical = 10.dp),
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ScannerSessionOverlayHud(
    state: RainCheckUiState,
    usesDarkChrome: Boolean,
    onTapStatusPill: () -> Unit,
    onCancelCheckIn: () -> Unit,
    onDismissNotification: (String?) -> Unit,
) {
    val view = LocalView.current
    val total = state.scannerSessionTotalCount
    val succeeded = state.scannerSessionSucceededCount
    val remaining = state.scannerSessionRemainingCount
    val notification = state.scannerOverlayNotification

    LaunchedEffect(notification?.id) {
        val activeNote = notification ?: return@LaunchedEffect
        performNotificationHaptic(view, activeNote.kind)
        delay(5_500L)
        onDismissNotification(activeNote.id)
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (total > 0) {
            SessionStatusPill(
                succeeded = succeeded,
                total = total,
                remaining = remaining,
                dryRun = state.dryRun,
                isCheckingIn = state.isCheckingIn,
                usesDarkChrome = usesDarkChrome,
                onClick = onTapStatusPill,
            )
        }

        AnimatedVisibility(
            visible = state.isCheckingIn,
            enter = fadeIn(tween(220)) + slideInVertically(tween(220)) { -it / 2 },
            exit = fadeOut(tween(180)) + slideOutVertically(tween(180)) { -it / 2 },
        ) {
            LiveProgressCard(
                state = state,
                usesDarkChrome = usesDarkChrome,
                onCancel = onCancelCheckIn,
            )
        }

        AnimatedVisibility(
            visible = !state.isCheckingIn && notification != null,
            enter = fadeIn(tween(220)) + slideInVertically(tween(220)) { -it / 2 },
            exit = fadeOut(tween(180)) + slideOutVertically(tween(180)) { -it / 2 },
        ) {
            notification?.let { note ->
                FloatingNotificationCard(
                    note = note,
                    usesDarkChrome = usesDarkChrome,
                    onDismiss = { onDismissNotification(note.id) },
                )
            }
        }
    }
}

@Composable
private fun SessionStatusPill(
    succeeded: Int,
    total: Int,
    remaining: Int,
    dryRun: Boolean,
    isCheckingIn: Boolean,
    usesDarkChrome: Boolean,
    onClick: () -> Unit,
) {
    val colors = LiquidTheme.colors
    val allDone = remaining == 0
    val text = when {
        allDone -> "本轮 $total/$total 全部成功 · 已暂停重复提交"
        dryRun -> "演练 · 本轮已签 $succeeded/$total · 剩余 $remaining"
        else -> "本轮已签 $succeeded/$total · 剩余 $remaining"
    }
    val successColor = if (usesDarkChrome) colors.darkChromeSuccess else colors.success
    val infoColor = if (usesDarkChrome) colors.darkChromeInfo else colors.accent
    val bgColor = if (usesDarkChrome) colors.darkChromePill else colors.elevatedSurface
    val borderColor = when {
        allDone -> successColor.copy(alpha = if (usesDarkChrome) 0.52f else 0.36f)
        usesDarkChrome -> Color.White.copy(alpha = 0.20f)
        else -> colors.hairline
    }
    val shadowColor = Color.Black.copy(alpha = if (usesDarkChrome) 0.32f else 0.08f)

    Row(
        modifier = Modifier
            .shadow(elevation = 8.dp, shape = CircleShape, ambientColor = shadowColor, spotColor = shadowColor)
            .clip(CircleShape)
            .background(bgColor)
            .border(width = LiquidMetrics.hairlineWidth, color = borderColor, shape = CircleShape)
            .clickable(
                enabled = !isCheckingIn,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = 14.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        if (allDone) {
            Icon(
                imageVector = Icons.Rounded.CheckCircle,
                contentDescription = null,
                tint = successColor,
                modifier = Modifier.size(14.dp),
            )
        } else {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(if (dryRun) infoColor else successColor),
            )
        }

        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold).tabular(),
            color = if (usesDarkChrome) Color.White else colors.primaryText,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun LiveProgressCard(
    state: RainCheckUiState,
    usesDarkChrome: Boolean,
    onCancel: () -> Unit,
) {
    val colors = LiquidTheme.colors
    val safeTotal = max(state.checkInTotalCount, 1)
    val progressText = if (state.dryRun) {
        "正在演练 ${state.checkInTotalCount} 个账号 (${state.checkInCompletedCount}/$safeTotal)"
    } else {
        "正在为 ${state.checkInTotalCount} 个账号签到 (${state.checkInCompletedCount}/$safeTotal)"
    }

    val subtitleText: String? = when {
        state.activeBatchSkippedCount > 0 && !state.dryRun ->
            "已自动跳过本轮已成功的 ${state.activeBatchSkippedCount} 个账号"
        state.scannerSessionSucceededLabels.isNotEmpty() && !state.dryRun -> {
            val liveNames = state.scannerSessionSucceededLabels
            val preview = liveNames.take(3).joinToString("、")
            val suffix = if (liveNames.size > 3) " 等 ${liveNames.size} 个" else ""
            "已成功：$preview$suffix"
        }
        else -> null
    }

    val shape = RoundedCornerShape(16.dp)
    val shadowColor = Color.Black.copy(alpha = if (usesDarkChrome) 0.42f else 0.14f)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .shadow(elevation = 12.dp, shape = shape, ambientColor = shadowColor, spotColor = shadowColor)
            .clip(shape)
            .background(if (usesDarkChrome) colors.darkChromeCard else colors.elevatedSurface)
            .border(
                width = 0.85.dp,
                color = if (usesDarkChrome) Color.White.copy(alpha = 0.22f) else colors.hairline,
                shape = shape,
            )
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        CircularProgressIndicator(
            modifier = Modifier.size(18.dp),
            strokeWidth = 2.dp,
            color = if (usesDarkChrome) Color.White else colors.accent,
        )

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = progressText,
                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold).tabular(),
                color = if (usesDarkChrome) Color.White else colors.primaryText,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitleText != null) {
                Text(
                    text = subtitleText,
                    style = MaterialTheme.typography.labelSmall.tabular(),
                    color = if (usesDarkChrome) Color.White.copy(alpha = 0.74f) else colors.secondaryText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        Box(
            modifier = Modifier
                .defaultMinSize(minWidth = 52.dp, minHeight = 30.dp)
                .clip(CircleShape)
                .background(if (usesDarkChrome) Color.White.copy(alpha = 0.16f) else colors.subtleSurface)
                .border(
                    width = LiquidMetrics.hairlineWidth,
                    color = if (usesDarkChrome) Color.White.copy(alpha = 0.24f) else colors.hairline,
                    shape = CircleShape,
                )
                .clickable(role = Role.Button, onClick = onCancel)
                .padding(horizontal = 12.dp, vertical = 6.dp)
                .semantics { contentDescription = "取消本次签到" },
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = "取消",
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                color = if (usesDarkChrome) Color.White else colors.primaryText,
                maxLines = 1,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FloatingNotificationCard(
    note: ScannerOverlayNotification,
    usesDarkChrome: Boolean,
    onDismiss: () -> Unit,
) {
    val colors = LiquidTheme.colors
    val kindIcon = when (note.kind) {
        ScannerOverlayNotification.Kind.SUCCESS -> Icons.Rounded.CheckCircle
        ScannerOverlayNotification.Kind.PARTIAL,
        ScannerOverlayNotification.Kind.WARNING,
        -> Icons.Rounded.WarningAmber
        ScannerOverlayNotification.Kind.FAILURE -> Icons.Rounded.Cancel
        ScannerOverlayNotification.Kind.INFO -> Icons.Rounded.Info
    }
    val accentColor = when (note.kind) {
        ScannerOverlayNotification.Kind.SUCCESS ->
            if (usesDarkChrome) colors.darkChromeSuccess else colors.success
        ScannerOverlayNotification.Kind.PARTIAL,
        ScannerOverlayNotification.Kind.WARNING,
        -> if (usesDarkChrome) colors.darkChromeWarning else colors.warning
        ScannerOverlayNotification.Kind.FAILURE ->
            if (usesDarkChrome) colors.darkChromeFailure else colors.destructive
        ScannerOverlayNotification.Kind.INFO ->
            if (usesDarkChrome) colors.darkChromeInfo else colors.accent
    }
    val borderColor = when (note.kind) {
        ScannerOverlayNotification.Kind.SUCCESS ->
            accentColor.copy(alpha = if (usesDarkChrome) 0.52f else 0.38f)
        ScannerOverlayNotification.Kind.PARTIAL,
        ScannerOverlayNotification.Kind.WARNING,
        -> accentColor.copy(alpha = if (usesDarkChrome) 0.55f else 0.42f)
        ScannerOverlayNotification.Kind.FAILURE ->
            accentColor.copy(alpha = if (usesDarkChrome) 0.55f else 0.42f)
        ScannerOverlayNotification.Kind.INFO ->
            accentColor.copy(alpha = if (usesDarkChrome) 0.50f else 0.36f)
    }

    val shape = RoundedCornerShape(LiquidMetrics.cornerRadiusBanner)
    val shadowColor = Color.Black.copy(alpha = if (usesDarkChrome) 0.44f else 0.15f)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .shadow(elevation = 14.dp, shape = shape, ambientColor = shadowColor, spotColor = shadowColor)
            .clip(shape)
            .background(if (usesDarkChrome) colors.darkChromeCard else colors.elevatedSurface)
            .border(width = 1.dp, color = borderColor, shape = shape)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = kindIcon,
                contentDescription = null,
                tint = accentColor,
                modifier = Modifier
                    .padding(top = 1.dp)
                    .size(18.dp),
            )

            Text(
                text = note.title,
                style = MaterialTheme.typography.titleSmall.tabular(),
                color = if (usesDarkChrome) Color.White else colors.primaryText,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )

            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(CircleShape)
                    .background(if (usesDarkChrome) Color.White.copy(alpha = 0.14f) else colors.subtleSurface)
                    .clickable(role = Role.Button, onClick = onDismiss)
                    .semantics { contentDescription = "关闭扫码结果通知" },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "关闭扫码结果通知",
                    tint = if (usesDarkChrome) Color.White.copy(alpha = 0.84f) else colors.secondaryText,
                    modifier = Modifier.size(14.dp),
                )
            }
        }

        if (note.succeededLabels.isNotEmpty()) {
            val isDryRunInfo = note.kind == ScannerOverlayNotification.Kind.INFO
            val maxDirect = if (note.succeededLabels.size > 8) 7 else 8
            val visibleLabels = note.succeededLabels.take(maxDirect)
            val overflowCount = max(0, note.succeededLabels.size - visibleLabels.size)
            val tagColor = if (isDryRunInfo) {
                if (usesDarkChrome) colors.darkChromeInfo else colors.accent
            } else {
                if (usesDarkChrome) colors.darkChromeSuccess else colors.success
            }

            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = if (isDryRunInfo) "已演练账号：" else "已成功账号：",
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = if (usesDarkChrome) Color.White.copy(alpha = 0.84f) else colors.secondaryText,
                )

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    visibleLabels.forEach { label ->
                        Row(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(tagColor.copy(alpha = if (usesDarkChrome) 0.24f else 0.13f))
                                .border(
                                    width = LiquidMetrics.hairlineWidth,
                                    color = tagColor.copy(alpha = if (usesDarkChrome) 0.50f else 0.30f),
                                    shape = CircleShape,
                                )
                                .padding(horizontal = 9.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                imageVector = if (isDryRunInfo) Icons.Rounded.Science else Icons.Rounded.Check,
                                contentDescription = null,
                                tint = if (usesDarkChrome) Color.White else tagColor,
                                modifier = Modifier.size(11.dp),
                            )
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = if (usesDarkChrome) Color.White else tagColor,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }

                    if (overflowCount > 0) {
                        Text(
                            text = "+$overflowCount 个",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold).tabular(),
                            color = if (usesDarkChrome) Color.White.copy(alpha = 0.88f) else colors.secondaryText,
                            maxLines = 1,
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(
                                    if (usesDarkChrome) Color.White.copy(alpha = 0.14f) else colors.subtleSurface,
                                )
                                .padding(horizontal = 9.dp, vertical = 5.dp),
                        )
                    }
                }
            }
        }

        if (note.failedSummaries.isNotEmpty()) {
            val warningDotColor = if (usesDarkChrome) colors.darkChromeWarning else colors.warning
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                note.failedSummaries.take(2).forEach { summary ->
                    Row(
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .padding(top = 6.dp)
                                .size(5.dp)
                                .clip(CircleShape)
                                .background(warningDotColor),
                        )
                        Text(
                            text = "待重试：$summary",
                            style = MaterialTheme.typography.labelMedium,
                            color = if (usesDarkChrome) Color.White.copy(alpha = 0.88f) else colors.primaryText,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                if (note.failedSummaries.size > 2) {
                    Text(
                        text = "+${note.failedSummaries.size - 2} 个失败请在记录页查看",
                        style = MaterialTheme.typography.labelSmall.tabular(),
                        color = if (usesDarkChrome) Color.White.copy(alpha = 0.68f) else colors.secondaryText,
                        modifier = Modifier.padding(start = 11.dp),
                    )
                }
            }
        }

        val detail = note.detail?.trim()
        if (!detail.isNullOrEmpty()) {
            Text(
                text = detail,
                style = MaterialTheme.typography.labelMedium,
                color = if (usesDarkChrome) Color.White.copy(alpha = 0.74f) else colors.secondaryText,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun ScanningViewfinder() {
    val sweep = rememberInfiniteTransition(label = "viewfinder")
    val progress by sweep.animateFloat(
        initialValue = .12f, targetValue = .88f,
        animationSpec = infiniteRepeatable(tween(1850), RepeatMode.Reverse),
        label = "scanLine",
    )
    Canvas(
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen },
    ) {
        val side = min(272.dp.toPx(), (size.minDimension - 48.dp.toPx()).coerceAtLeast(1f))
        val left = (size.width - side) / 2f
        val top = (size.height - side) / 2f
        val cornerRadius = 26.dp.toPx()

        drawRect(color = Color.Black.copy(alpha = 0.36f))

        drawRoundRect(
            color = Color.Transparent,
            topLeft = Offset(left, top),
            size = Size(side, side),
            cornerRadius = CornerRadius(cornerRadius, cornerRadius),
            blendMode = BlendMode.Clear,
        )

        drawRoundRect(
            color = Color.White.copy(alpha = .52f),
            topLeft = Offset(left, top),
            size = Size(side, side),
            cornerRadius = CornerRadius(cornerRadius, cornerRadius),
            style = Stroke(width = 1.dp.toPx()),
        )
        val diameter = cornerRadius * 2
        val guideColor = Color.White
        for (corner in 0..3) {
            val x = if (corner == 1 || corner == 2) left + side - diameter else left
            val y = if (corner >= 2) top + side - diameter else top
            drawArc(
                guideColor, 180f + corner * 90f, 90f, false, Offset(x, y), Size(diameter, diameter),
                style = Stroke(width = 4.dp.toPx(), cap = StrokeCap.Round),
            )
        }
        val y = top + progress * side
        val line = Brush.horizontalGradient(
            listOf(Color.Transparent, guideColor, Color.Transparent), left, left + side,
        )
        drawLine(line, Offset(left, y), Offset(left + side, y), strokeWidth = 2.dp.toPx())
    }
}

@Composable
private fun FocusReticleView(indicator: FocusIndicatorState) {
    val density = LocalDensity.current
    val reticleSize = 64.dp
    val halfSizePx = with(density) { (reticleSize / 2).toPx() }
    val scale = remember(indicator.id) { Animatable(1.24f) }
    val alpha = remember(indicator.id) { Animatable(0f) }

    LaunchedEffect(indicator.id) {
        val scaleJob = launch {
            scale.animateTo(
                targetValue = 1f,
                animationSpec = spring(
                    dampingRatio = 0.78f,
                    stiffness = Spring.StiffnessMedium,
                ),
            )
        }
        alpha.animateTo(targetValue = 1f, animationSpec = tween(durationMillis = 160))
        scaleJob.join()
        delay(650L)
        alpha.animateTo(targetValue = 0f, animationSpec = tween(durationMillis = 280))
    }

    val shape = RoundedCornerShape(14.dp)
    Box(
        modifier = Modifier
            .offset {
                IntOffset(
                    x = (indicator.offset.x - halfSizePx).roundToInt(),
                    y = (indicator.offset.y - halfSizePx).roundToInt(),
                )
            }
            .size(reticleSize)
            .scale(scale.value)
            .alpha(alpha.value)
            .shadow(
                elevation = 4.dp,
                shape = shape,
                ambientColor = Color.Black.copy(alpha = 0.32f),
                spotColor = Color.Black.copy(alpha = 0.32f),
            )
            .border(
                width = 1.5.dp,
                color = Color.White.copy(alpha = 0.92f),
                shape = shape,
            ),
    )
}

@Composable
private fun ScannerFallbackView(
    icon: ImageVector,
    title: String,
    message: String,
    showPermissionOrSettingsButton: Boolean,
    canRequestPermissionDirectly: Boolean,
    isDecodingPhoto: Boolean,
    onRequestPermission: () -> Unit,
    onOpenSettings: () -> Unit,
    onPickPhoto: () -> Unit,
    onManualPaste: () -> Unit,
    onClose: () -> Unit,
) {
    val colors = LiquidTheme.colors
    LiquidCanvas {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding(),
        ) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(horizontal = LiquidMetrics.pageHorizontalPadding, vertical = 16.dp)
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(colors.glassCapsuleSurface)
                    .border(width = LiquidMetrics.hairlineWidth, color = colors.hairline, shape = CircleShape)
                    .clickable(role = Role.Button, onClick = onClose)
                    .semantics { contentDescription = "关闭扫码" },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "关闭扫码",
                    tint = colors.primaryText,
                    modifier = Modifier.size(20.dp),
                )
            }

            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .fillMaxWidth()
                    .padding(horizontal = LiquidMetrics.pageHorizontalPadding),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(24.dp),
            ) {
                LiquidEmptyState(
                    icon = icon,
                    title = title,
                    message = message,
                )

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = 340.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (showPermissionOrSettingsButton) {
                        if (canRequestPermissionDirectly) {
                            LiquidPrimaryButton(
                                text = "授予相机权限",
                                fullWidth = true,
                                onClick = onRequestPermission,
                            )
                            LiquidSecondaryButton(
                                text = "前往系统设置",
                                fullWidth = true,
                                onClick = onOpenSettings,
                            )
                        } else {
                            LiquidPrimaryButton(
                                text = "前往系统设置",
                                fullWidth = true,
                                onClick = onOpenSettings,
                            )
                        }

                        LiquidSecondaryButton(
                            text = "从相册选择",
                            icon = Icons.Rounded.PhotoLibrary,
                            enabled = !isDecodingPhoto,
                            fullWidth = true,
                            onClick = onPickPhoto,
                        )
                    } else {
                        LiquidPrimaryButton(
                            text = "从相册选择",
                            icon = Icons.Rounded.PhotoLibrary,
                            enabled = !isDecodingPhoto,
                            fullWidth = true,
                            onClick = onPickPhoto,
                        )
                    }

                    LiquidSecondaryButton(
                        text = "改为粘贴链接",
                        fullWidth = true,
                        onClick = onManualPaste,
                    )
                }
            }
        }
    }
}

@Composable
private fun CameraXContinuousPreview(
    previewView: PreviewView,
    onQrCandidate: (String) -> Unit,
    onCameraBound: (Camera) -> Unit,
    onUnavailable: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val mainExecutor = remember(context) { ContextCompat.getMainExecutor(context) }

    val latestOnQrCandidate by rememberUpdatedState(onQrCandidate)
    val latestOnCameraBound by rememberUpdatedState(onCameraBound)
    val latestOnUnavailable by rememberUpdatedState(onUnavailable)

    DisposableEffect(lifecycleOwner, previewView) {
        val disposed = AtomicBoolean(false)
        val analysisExecutor = Executors.newSingleThreadExecutor()
        val providerFuture = ProcessCameraProvider.getInstance(context)
        var cameraProvider: ProcessCameraProvider? = null

        providerFuture.addListener(
            {
                if (disposed.get()) return@addListener
                runCatching {
                    val provider = providerFuture.get()
                    if (disposed.get()) return@runCatching
                    cameraProvider = provider

                    val selector = when {
                        provider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA) ->
                            CameraSelector.DEFAULT_BACK_CAMERA
                        provider.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA) ->
                            CameraSelector.DEFAULT_FRONT_CAMERA
                        else -> {
                            latestOnUnavailable("当前设备没有可用的后置摄像头，可从相册选择二维码图片或改用粘贴链接。")
                            return@runCatching
                        }
                    }

                    val preview = Preview.Builder().build().also {
                        it.surfaceProvider = previewView.surfaceProvider
                    }

                    val resolutionSelector = ResolutionSelector.Builder()
                        .setResolutionStrategy(
                            ResolutionStrategy(
                                AndroidSize(1280, 720),
                                ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER,
                            ),
                        )
                        .build()

                    val analysis = ImageAnalysis.Builder()
                        .setResolutionSelector(resolutionSelector)
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
                        .build()

                    analysis.setAnalyzer(
                        analysisExecutor,
                        ContinuousZxingQrAnalyzer { content ->
                            mainExecutor.execute {
                                if (!disposed.get()) {
                                    latestOnQrCandidate(content)
                                }
                            }
                        },
                    )

                    provider.unbindAll()
                    if (disposed.get()) return@runCatching
                    val camera = provider.bindToLifecycle(lifecycleOwner, selector, preview, analysis)
                    latestOnCameraBound(camera)
                }.onFailure { err ->
                    if (!disposed.get()) {
                        Log.e("QrScannerScreen", "CameraX 初始化失败", err)
                        latestOnUnavailable("无法初始化相机输入，可从相册选择二维码图片或改用粘贴链接。")
                    }
                }
            },
            mainExecutor,
        )

        onDispose {
            disposed.set(true)
            runCatching { cameraProvider?.unbindAll() }
            analysisExecutor.shutdown()
        }
    }

    AndroidView(
        factory = { previewView },
        modifier = modifier,
    )
}

/**
 * 持续帧解析器（纯 ZXing Core YUV 亮度提取）：
 * - 零单次退出限制，持续输出有效二维码；
 * - 相同二维码在 150ms 窗口内合并防抖，二维码变化时零延迟立即回调。
 */
private class ContinuousZxingQrAnalyzer(
    private val onCandidate: (String) -> Unit,
) : ImageAnalysis.Analyzer {

    private val reader = MultiFormatReader().apply {
        setHints(
            mapOf(
                DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
                DecodeHintType.TRY_HARDER to true,
                DecodeHintType.ALSO_INVERTED to true,
                DecodeHintType.CHARACTER_SET to "UTF-8",
            ),
        )
    }

    private var lastAnalyzedNanos = 0L
    private var lastForwardedCode: String? = null
    private var lastForwardedNanos = 0L
    private var yBuffer = ByteArray(0)

    override fun analyze(image: ImageProxy) {
        try {
            val nowNanos = SystemClock.elapsedRealtimeNanos()
            if (lastAnalyzedNanos != 0L && nowNanos - lastAnalyzedNanos < ANALYZE_INTERVAL_NANOS) {
                return
            }
            lastAnalyzedNanos = nowNanos

            val plane = image.planes.firstOrNull() ?: return
            val width = image.width
            val height = image.height
            if (width <= 0 || height <= 0) return

            val luminance = extractYPlane(plane, width, height)
            val source = PlanarYUVLuminanceSource(
                luminance,
                width,
                height,
                0,
                0,
                width,
                height,
                false,
            )

            val decoded = decodeSafe(BinaryBitmap(HybridBinarizer(source)))
                ?: decodeSafe(BinaryBitmap(GlobalHistogramBinarizer(source)))

            val text = decoded?.trim()
            if (!text.isNullOrEmpty()) {
                val forwardNow = SystemClock.elapsedRealtimeNanos()
                if (lastForwardedCode == text && forwardNow - lastForwardedNanos < SAME_CODE_COALESCE_NANOS) {
                    return
                }
                lastForwardedCode = text
                lastForwardedNanos = forwardNow
                onCandidate(text)
            }
        } finally {
            image.close()
        }
    }

    private fun extractYPlane(plane: ImageProxy.PlaneProxy, width: Int, height: Int): ByteArray {
        val required = width * height
        if (yBuffer.size != required) {
            yBuffer = ByteArray(required)
        }
        val buffer = plane.buffer
        buffer.rewind()
        val rowStride = plane.rowStride
        val pixelStride = plane.pixelStride

        if (pixelStride == 1 && rowStride == width) {
            buffer.get(yBuffer, 0, required)
            return yBuffer
        }

        val rowData = ByteArray(rowStride)
        for (row in 0 until height) {
            val bytesToRead = min(rowStride, buffer.remaining())
            if (bytesToRead <= 0) break
            buffer.get(rowData, 0, bytesToRead)
            val dstOffset = row * width
            if (pixelStride == 1) {
                System.arraycopy(rowData, 0, yBuffer, dstOffset, min(width, bytesToRead))
            } else {
                for (col in 0 until width) {
                    val srcIdx = col * pixelStride
                    if (srcIdx < bytesToRead) {
                        yBuffer[dstOffset + col] = rowData[srcIdx]
                    }
                }
            }
        }
        return yBuffer
    }

    private fun decodeSafe(bitmap: BinaryBitmap): String? {
        return try {
            reader.decodeWithState(bitmap).text
        } catch (_: Throwable) {
            null
        } finally {
            reader.reset()
        }
    }

    companion object {
        private const val ANALYZE_INTERVAL_NANOS = 90_000_000L
        private const val SAME_CODE_COALESCE_NANOS = 150_000_000L
    }
}

private fun formatZoomLabel(factor: Float, alwaysShowDecimal: Boolean): String {
    val rounded = round(factor * 10.0) / 10.0
    return if (!alwaysShowDecimal && abs(rounded - round(rounded)) < 0.05) {
        "${round(rounded).toInt()}×"
    } else {
        String.format(Locale.US, "%.1f×", rounded)
    }
}

private fun performLightImpactHaptic(view: View) {
    view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
}

private fun performNotificationHaptic(view: View, kind: ScannerOverlayNotification.Kind) {
    val constant = when (kind) {
        ScannerOverlayNotification.Kind.SUCCESS ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                HapticFeedbackConstants.CONFIRM
            } else {
                HapticFeedbackConstants.LONG_PRESS
            }
        ScannerOverlayNotification.Kind.PARTIAL,
        ScannerOverlayNotification.Kind.WARNING,
        -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            HapticFeedbackConstants.REJECT
        } else {
            HapticFeedbackConstants.KEYBOARD_TAP
        }
        ScannerOverlayNotification.Kind.FAILURE ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                HapticFeedbackConstants.REJECT
            } else {
                HapticFeedbackConstants.LONG_PRESS
            }
        ScannerOverlayNotification.Kind.INFO ->
            HapticFeedbackConstants.CLOCK_TICK
    }
    view.performHapticFeedback(constant)
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
