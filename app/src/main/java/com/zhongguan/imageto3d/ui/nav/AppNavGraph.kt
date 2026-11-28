package com.zhongguan.imageto3d.ui.nav

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.zhongguan.imageto3d.camera.CameraCaptureScreen
import com.zhongguan.imageto3d.data.Prefs
import com.zhongguan.imageto3d.ui.ModelStateViewModel
import com.zhongguan.imageto3d.ui.generating.GeneratingScreen
import com.zhongguan.imageto3d.ui.home.HomeScreen
import com.zhongguan.imageto3d.ui.onboarding.OnboardingScreen
import com.zhongguan.imageto3d.inference.GenerationMode
import com.zhongguan.imageto3d.inference.GenerationStats
import com.zhongguan.imageto3d.inference.Scene3D
import com.zhongguan.imageto3d.inference.SelectionHint
import com.zhongguan.imageto3d.ui.SceneHolder
import com.zhongguan.imageto3d.ui.preview.PreviewScreen
import com.zhongguan.imageto3d.ui.preview.ScenePreviewScreen
import com.zhongguan.imageto3d.ui.multiview.MultiViewCaptureScreen
import com.zhongguan.imageto3d.ui.settings.SettingsScreen
import kotlinx.coroutines.launch

object Routes {
    const val ONBOARDING = "onboarding"
    const val HOME = "home"
    const val CAMERA = "camera"
    const val PREVIEW = "preview"
    const val GENERATING = "generating"
    const val SCENE_PREVIEW = "scene_preview"
    const val SETTINGS = "settings"
    const val MULTIVIEW = "multiview"
}

@Composable
fun AppNavGraph(navController: NavHostController = rememberNavController()) {
    val context = LocalContext.current
    val prefs = remember { Prefs(context) }
    val scope = rememberCoroutineScope()

    // Activity 级共享：首页与设置页读同一份状态，跨页改动即时同步
    val modelVm: ModelStateViewModel = viewModel()
    // 生成结果过大，不能走导航参数，用 ViewModel 传引用
    val sceneHolder: SceneHolder = viewModel()
    val modelStatus by modelVm.status.collectAsStateWithLifecycle()

    val onboarded by prefs.onboarded.collectAsState(initial = null)

    // 选中图片的本地文件路径（Photo Picker 已拷贝到 app 私有目录）
    var selectedPath by rememberSaveable { mutableStateOf<String?>(null) }
    // 生成模式与框选（归一化坐标存 4 个 float）
    var genMode by rememberSaveable { mutableStateOf(GenerationMode.SCENE.name) }
    var selL by rememberSaveable { mutableStateOf(0.2f) }
    var selT by rememberSaveable { mutableStateOf(0.2f) }
    var selR by rememberSaveable { mutableStateOf(0.8f) }
    var selB by rememberSaveable { mutableStateOf(0.8f) }

    // 导出历史（供首页与设置页共用同一份数据源）
    val exportHistory by sceneHolder.exportHistory.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) { modelVm.refresh() }

    val onboardedNow = onboarded
    if (onboardedNow == null) return

    NavHost(
        navController = navController,
        startDestination = if (onboardedNow) Routes.HOME else Routes.ONBOARDING,
    ) {
        composable(Routes.ONBOARDING) {
            OnboardingScreen(
                modelSizeText = modelStatus.sizeText.ifBlank { "100 MB" },
                onStartDownload = {
                    scope.launch { prefs.setOnboarded(true) }
                    navController.navigate(Routes.HOME) {
                        popUpTo(Routes.ONBOARDING) { inclusive = true }
                    }
                    navController.navigate(Routes.SETTINGS)
                },
                onSkip = {
                    scope.launch { prefs.setOnboarded(true) }
                    navController.navigate(Routes.HOME) {
                        popUpTo(Routes.ONBOARDING) { inclusive = true }
                    }
                },
            )
        }

        composable(Routes.HOME) {
            HomeScreen(
                onOpenSettings = { navController.navigate(Routes.SETTINGS) },
                onOpenCamera = { navController.navigate(Routes.CAMERA) },
                onOpenMultiView = { navController.navigate(Routes.MULTIVIEW) },
                onImageReady = { path ->
                    selectedPath = path
                    navController.navigate(Routes.PREVIEW)
                },
                modelState = modelStatus.state,
                exportHistory = exportHistory,
            )
        }

        composable(Routes.MULTIVIEW) {
            MultiViewCaptureScreen(
                onCancel = { navController.popBackStack() },
                onCompleted = { scene ->
                    val vc = when (scene) {
                        is Scene3D.Points -> scene.data.pointCount
                        is Scene3D.Mesh -> scene.data.vertexCount
                    }
                    sceneHolder.put(
                        scene,
                        GenerationStats(
                            vertexCount = vc,
                            triangleCount = 0,
                            totalMs = 0, preprocessMs = 0, inferenceMs = 0,
                            postprocessMs = 0, meshingMs = 0,
                        ),
                        sourcePath = "multiview",
                    )
                    navController.navigate(Routes.SCENE_PREVIEW) {
                        popUpTo(Routes.MULTIVIEW) { inclusive = true }
                    }
                },
            )
        }

        composable(Routes.CAMERA) {
            CameraCaptureScreen(
                onCaptured = { path ->
                    selectedPath = path
                    navController.popBackStack(Routes.CAMERA, inclusive = true)
                    navController.navigate(Routes.PREVIEW)
                },
                onCancel = { navController.popBackStack() },
                onError = { navController.popBackStack() },
            )
        }

        composable(Routes.PREVIEW) {
            PreviewScreen(
                imagePath = selectedPath,
                onBack = { navController.popBackStack(Routes.HOME, inclusive = false) },
                onGenerate = { path, mode, hint ->
                    selectedPath = path
                    genMode = mode.name
                    if (hint != null) {
                        // 存归一化比例：hint 是按 1000×1000 换算的，除以 1000 还原
                        selL = hint.left / 1000f
                        selT = hint.top / 1000f
                        selR = hint.right / 1000f
                        selB = hint.bottom / 1000f
                    }
                    navController.navigate(Routes.GENERATING)
                },
                modelReady = modelStatus.state == com.zhongguan.imageto3d.ui.ModelState.READY,
            )
        }

        composable(Routes.GENERATING) {
            val path = selectedPath
            if (path == null) {
                LaunchedEffect(Unit) { navController.popBackStack() }
            } else {
                val mode = runCatching { GenerationMode.valueOf(genMode) }
                    .getOrDefault(GenerationMode.SCENE)
                val hint = if (mode == GenerationMode.MODEL) {
                    SelectionHint.fromNormalized(selL, selT, selR, selB, 1000, 1000)
                } else {
                    null
                }
                GeneratingScreen(
                    sourcePath = path,
                    mode = mode,
                    selection = hint,
                    onBack = {
                        navController.popBackStack(Routes.PREVIEW, inclusive = false)
                    },
                    onResult = { scene, stats, srcPath ->
                        sceneHolder.put(scene, stats, srcPath)
                        navController.navigate(Routes.SCENE_PREVIEW)
                    },
                    onRetry = { },
                )
            }
        }

        composable(Routes.SCENE_PREVIEW) {
            ScenePreviewScreen(
                onBack = { navController.popBackStack(Routes.HOME, inclusive = false) },
                holder = sceneHolder,
            )
        }

        composable(Routes.SETTINGS) {
            SettingsScreen(
                onBack = {
                    navController.popBackStack()
                    modelVm.refresh()
                },
                onModelChanged = { modelVm.refresh() },
            )
        }
    }
}
