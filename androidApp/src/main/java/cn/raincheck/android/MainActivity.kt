package cn.raincheck.android

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Group
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import cn.raincheck.android.data.ReportExporter
import cn.raincheck.android.ui.components.FloatingLiquidTabBar
import cn.raincheck.android.ui.components.LiquidCanvas
import cn.raincheck.android.ui.components.LiquidTabItem
import cn.raincheck.android.ui.components.LiquidToastPill
import cn.raincheck.android.ui.components.LocalGlassSource
import cn.raincheck.android.ui.screens.AccountsScreen
import cn.raincheck.android.ui.screens.DisclaimerGate
import cn.raincheck.android.ui.screens.QrScannerScreen
import cn.raincheck.android.ui.screens.ResultsScreen
import cn.raincheck.android.ui.screens.SignScreen
import cn.raincheck.android.ui.theme.LiquidMetrics
import cn.raincheck.android.ui.theme.RainCheckTheme
import cn.raincheck.android.viewmodel.NavTab
import cn.raincheck.android.viewmodel.RainCheckUiState
import cn.raincheck.android.viewmodel.RainCheckViewModel
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val app = application as RainCheckApp
        setContent {
            val darkTheme = isSystemInDarkTheme()
            if (!app.hasAcceptedDisclaimer) {
                RainCheckTheme(darkTheme = darkTheme) {
                    DisclaimerGate(lines = app.disclaimerLines, onAccept = app::acceptDisclaimer)
                }
                return@setContent
            }

            val vm: RainCheckViewModel = viewModel(factory = RainCheckViewModel.Factory)
            val state by vm.uiState.collectAsStateWithLifecycle()

            val useLightSystemBarIcons = darkTheme || state.showScanner
            DisposableEffect(useLightSystemBarIcons) {
                val barStyle = if (useLightSystemBarIcons) {
                    SystemBarStyle.dark(Color.TRANSPARENT)
                } else {
                    SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                }
                enableEdgeToEdge(
                    statusBarStyle = barStyle,
                    navigationBarStyle = barStyle,
                )
                onDispose {}
            }

            RainCheckTheme(darkTheme = darkTheme) {
                RainCheckRoot(state = state, vm = vm)
            }
        }
    }
}

@Composable
private fun RainCheckRoot(
    state: RainCheckUiState,
    vm: RainCheckViewModel,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    // 每次应用启动或回到前台时自动检查并续期临期/超间隔的登录凭据
    DisposableEffect(lifecycleOwner, vm) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_START) {
                vm.triggerAutoRenewalIfNeeded()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    // 系统返回键优先退出全屏持续扫码覆盖层
    BackHandler(enabled = state.showScanner) {
        vm.closeScanner(openManualPaste = false)
    }

    // 触发 FileProvider 系统分享面板（支持当前批次 / 单条历史 / 全部历史脱敏 JSON）
    LaunchedEffect(state.pendingShareFile) {
        val file = state.pendingShareFile ?: return@LaunchedEffect
        vm.consumePendingShareFile()
        runCatching {
            context.startActivity(ReportExporter.createShareIntent(context, file))
        }.onFailure { err ->
            vm.showToast(
                message = "无法拉起系统分享：${err.message ?: err.javaClass.simpleName}",
                isError = true,
            )
        }
    }

    val tabItems = remember {
        listOf(
            LiquidTabItem(
                key = NavTab.SIGN.key,
                label = "签到",
                icon = Icons.Rounded.QrCodeScanner,
            ),
            LiquidTabItem(
                key = NavTab.ACCOUNTS.key,
                label = "账号",
                icon = Icons.Rounded.Group,
            ),
            LiquidTabItem(
                key = NavTab.RESULTS.key,
                label = "记录",
                icon = Icons.Rounded.History,
            ),
        )
    }

    // 缓存最后一次非空提示文案，确保滑出退场动画期间文字不突然闪烁为空
    val activeToast = state.toastMessage?.takeIf { it.isNotBlank() }
    var lastDisplayedToast by remember { mutableStateOf("") }
    if (activeToast != null) {
        lastDisplayedToast = activeToast
    }

    val pages = rememberSaveableStateHolder()
    val pageLayer = rememberLayerBackdrop()
    Box(Modifier.fillMaxSize()) {
        val capture = if (android.os.Build.VERSION.SDK_INT >= 31) Modifier.layerBackdrop(pageLayer) else Modifier
        LiquidCanvas(capture) {
            AnimatedContent(
                targetState = state.selectedTab,
                modifier = Modifier.align(Alignment.Center).widthIn(max = 680.dp).fillMaxSize()
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)),
                transitionSpec = {
                    val direction = if (targetState.ordinal > initialState.ordinal) 1 else -1
                    (slideInHorizontally(tween(310)) { direction * it / 6 } + fadeIn(tween(240))) togetherWith
                        (slideOutHorizontally(tween(220)) { -direction * it / 7 } + fadeOut(tween(155)))
                },
                label = "pageTransition",
            ) { tab ->
                pages.SaveableStateProvider(tab.key) {
                    when (tab) {
                        NavTab.SIGN -> SignScreen(state, vm, Modifier.fillMaxSize())
                        NavTab.ACCOUNTS -> AccountsScreen(state, vm, Modifier.fillMaxSize())
                        NavTab.RESULTS -> ResultsScreen(state, vm, Modifier.fillMaxSize())
                    }
                }
            }
        }

        CompositionLocalProvider(LocalGlassSource provides pageLayer) {
            if (!state.showScanner) {
                FloatingLiquidTabBar(
                    items = tabItems,
                    selectedKey = state.selectedTab.key,
                    onSelect = { key ->
                        val next = NavTab.entries.firstOrNull { it.key == key } ?: NavTab.SIGN
                        vm.selectTab(next)
                    },
                    modifier = Modifier.align(Alignment.BottomCenter),
                )
            }

            // 顶部悬浮毛玻璃 Toast（非阻塞，与 iOS RootTabView.swift 对齐）
            AnimatedVisibility(
                visible = activeToast != null && !state.showScanner,
                enter = slideInVertically(
                    animationSpec = spring(
                        dampingRatio = 0.86f,
                        stiffness = Spring.StiffnessMediumLow,
                    ),
                    initialOffsetY = { -it },
                ) + fadeIn(animationSpec = tween(180)),
                exit = slideOutVertically(
                    animationSpec = tween(180),
                    targetOffsetY = { -it },
                ) + fadeOut(animationSpec = tween(160)),
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(
                        top = 12.dp,
                        start = LiquidMetrics.pageHorizontalPadding,
                        end = LiquidMetrics.pageHorizontalPadding,
                    ),
            ) {
                if (lastDisplayedToast.isNotEmpty()) {
                    LiquidToastPill(message = lastDisplayedToast)
                }
            }
        }

        // CameraX owns a separate preview surface. Keep it outside both capture layers.
        if (state.showScanner) {
            QrScannerScreen(state, vm, Modifier.fillMaxSize())
        }
    }
}
