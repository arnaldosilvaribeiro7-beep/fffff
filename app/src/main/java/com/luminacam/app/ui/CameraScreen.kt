package com.luminacam.app.ui

import android.content.Context
import android.graphics.Bitmap
import android.widget.Toast
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CropPortrait
import androidx.compose.material.icons.rounded.FlashAuto
import androidx.compose.material.icons.rounded.FlashOff
import androidx.compose.material.icons.rounded.FlashOn
import androidx.compose.material.icons.rounded.FlipCameraAndroid
import androidx.compose.material.icons.rounded.HdrStrong
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.luminacam.app.ai.CompositionAssistant
import com.luminacam.app.ai.LocalCompositionAnalyzer
import com.luminacam.app.ai.ModelInstallState
import com.luminacam.app.ai.NeuralModelManager
import com.luminacam.app.ai.NeuralModelSpec
import com.luminacam.app.ai.OnDeviceAiEngine
import com.luminacam.app.camera.CameraCapabilities
import com.luminacam.app.camera.CameraController
import com.luminacam.app.camera.HorizonSensor
import com.luminacam.app.camera.RootCameraStatus
import com.luminacam.app.camera.RootCameraTuner
import com.luminacam.app.model.AspectRatioMode
import com.luminacam.app.model.CameraMode
import com.luminacam.app.model.CameraThemeFilter
import com.luminacam.app.model.CaptureProgressState
import com.luminacam.app.model.CapturedPhoto
import com.luminacam.app.model.CompositionCoachState
import com.luminacam.app.model.FlashMode
import com.luminacam.app.model.SubjectTrackState
import com.luminacam.app.model.TimerMode
import com.luminacam.app.processing.AdvancedCompPhotoConfig
import com.luminacam.app.processing.CinematicEffect
import com.luminacam.app.processing.LibPatcherConfig
import com.luminacam.app.processing.MultiFramePhotoProcessor
import com.luminacam.app.processing.XmlProfileManager
import com.luminacam.app.ui.components.AiCoachSuggestionBar
import com.luminacam.app.ui.components.CameraModeSelectorRow
import com.luminacam.app.ui.components.CameraTopBar
import com.luminacam.app.ui.components.CinematicEffectPanel
import com.luminacam.app.ui.components.PhotoPreviewDialog
import com.luminacam.app.ui.components.PhotoThumbnailButton
import com.luminacam.app.ui.components.ProTelemetry
import com.luminacam.app.ui.components.ProViewfinderHud
import com.luminacam.app.ui.components.QuickActionRow
import com.luminacam.app.ui.components.ShutterButtonCore
import com.luminacam.app.ui.components.ShutterControlRow
import com.luminacam.app.ui.components.ViewfinderOverlays
import com.luminacam.app.ui.theme.AccentBlue
import com.luminacam.app.ui.theme.AccentBlueLight
import com.luminacam.app.ui.theme.CameraBlack
import com.luminacam.app.ui.theme.CameraBlueDark
import com.luminacam.app.ui.theme.CameraSurfaceElevated
import com.luminacam.app.ui.theme.OverlayPillDark
import com.luminacam.app.ui.theme.TextPrimary
import com.luminacam.app.ui.theme.TextSecondary
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val PREFS_NAME = "luminacam_prefs"
private const val KEY_THEME_FILTER = "theme_filter"
private const val KEY_CINEMATIC_EFFECT = "cinematic_effect"
private const val KEY_ASPECT_RATIO = "aspect_ratio"
private const val KEY_FLASH_MODE = "flash_mode"
private const val KEY_TIMER_MODE = "timer_mode"
private const val KEY_SHOW_GRID = "show_grid"
private const val KEY_EXPOSURE_COMP = "exposure_comp"
private const val KEY_MANUAL_EXP_ENABLED = "manual_exp_enabled"
private const val KEY_MANUAL_ISO = "manual_iso"
private const val KEY_MANUAL_SHUTTER_MS = "manual_shutter_ms"
private const val KEY_ROOT_CAMERA_ENABLED = "root_camera_enabled"
private const val PREFS_AI = "ai_prefs"
private const val KEY_AI_AUTO_DOWNLOAD = "ai_auto_download"
private const val KEY_SMART_ANTI_BLUR = "smart_anti_blur_enabled"

@Composable
fun CameraScreen() {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    val prefs = remember { context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) }
    val cameraController = remember { CameraController(context) }
    val horizonSensor = remember { HorizonSensor(context) }
    val previewView = remember {
        PreviewView(context).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        }
    }

    var cameraMode by remember { mutableStateOf(CameraMode.PHOTO) }
    var aspectRatio by remember {
        val saved = prefs.getString(KEY_ASPECT_RATIO, AspectRatioMode.RATIO_3_4.name)
        mutableStateOf(AspectRatioMode.entries.firstOrNull { it.name == saved } ?: AspectRatioMode.RATIO_3_4)
    }
    var flashMode by remember {
        val saved = prefs.getString(KEY_FLASH_MODE, FlashMode.OFF.name)
        mutableStateOf(FlashMode.entries.firstOrNull { it.name == saved } ?: FlashMode.OFF)
    }
    var themeFilter by remember {
        val saved = prefs.getString(KEY_THEME_FILTER, CameraThemeFilter.NONE.name)
        mutableStateOf(CameraThemeFilter.entries.firstOrNull { it.name == saved } ?: CameraThemeFilter.NONE)
    }
    var timerMode by remember {
        val saved = prefs.getString(KEY_TIMER_MODE, TimerMode.OFF.name)
        mutableStateOf(TimerMode.entries.firstOrNull { it.name == saved } ?: TimerMode.OFF)
    }
    var showGrid by remember { mutableStateOf(prefs.getBoolean(KEY_SHOW_GRID, true)) }
    var smartAntiBlurEnabled by remember { mutableStateOf(prefs.getBoolean(KEY_SMART_ANTI_BLUR, false)) }
    var useFrontCamera by remember { mutableStateOf(false) }

    var currentZoom by remember { mutableFloatStateOf(1f) }
    var minZoom by remember { mutableFloatStateOf(0.5f) }
    var maxZoom by remember { mutableFloatStateOf(8f) }
    var rollDegrees by remember { mutableFloatStateOf(0f) }

    var subjectState by remember { mutableStateOf(SubjectTrackState()) }
    var coachState by remember { mutableStateOf(CompositionCoachState()) }
    var captureState by remember { mutableStateOf<CaptureProgressState>(CaptureProgressState.Idle) }
    var lastPhoto by remember { mutableStateOf<CapturedPhoto?>(null) }

    var latestSceneMetrics by remember {
        mutableStateOf(LocalCompositionAnalyzer.SceneMetrics(128f, 128f, 128f, 0f, 0f))
    }

    var sensorCaps by remember(useFrontCamera) {
        mutableStateOf(CameraCapabilities.inspect(context, useFrontCamera))
    }
    var libPatcher by remember(useFrontCamera) {
        mutableStateOf(LibPatcherConfig.load(prefs, useFrontCamera))
    }
    var exposureCompNormalized by remember {
        mutableFloatStateOf(prefs.getFloat(KEY_EXPOSURE_COMP, 0f))
    }
    var manualExposureEnabled by remember {
        mutableStateOf(prefs.getBoolean(KEY_MANUAL_EXP_ENABLED, false))
    }
    var manualIso by remember {
        mutableIntStateOf(prefs.getInt(KEY_MANUAL_ISO, 400))
    }
    var manualShutterMs by remember {
        mutableFloatStateOf(prefs.getFloat(KEY_MANUAL_SHUTTER_MS, 16f))
    }
    var rootCameraEnabled by remember { mutableStateOf(prefs.getBoolean(KEY_ROOT_CAMERA_ENABLED, false)) }
    var rootStatus by remember { mutableStateOf<RootCameraStatus?>(null) }
    var advancedConfig by remember { mutableStateOf(AdvancedCompPhotoConfig.load(prefs)) }
    var aiAutoDownload by remember {
        val aiPrefs = context.getSharedPreferences(PREFS_AI, Context.MODE_PRIVATE)
        mutableStateOf(aiPrefs.getBoolean(KEY_AI_AUTO_DOWNLOAD, false))
    }
    var xmlProfiles by remember { mutableStateOf(XmlProfileManager.listProfiles(context)) }
    var proTelemetry by remember { mutableStateOf(ProTelemetry()) }

    fun checkSrModelInstalled(): Boolean {
        return runCatching {
            NeuralModelManager.inspectModels(context)
                .firstOrNull { it.spec == NeuralModelSpec.REAL_ESRGAN_X4PLUS }
                ?.installState == ModelInstallState.INSTALLED_READY
        }.getOrDefault(false)
    }
    var isSrModelInstalled by remember { mutableStateOf(checkSrModelInstalled()) }

    LaunchedEffect(rootCameraEnabled) {
        rootStatus = if (rootCameraEnabled) {
            RootCameraTuner.applyRootCameraTuning(freezeActive = false)
        } else {
            null
        }
    }

    var rawRebindTrigger by remember { mutableIntStateOf(0) }
    var showSettings by remember { mutableStateOf(false) }
    var showPhotoPreview by remember { mutableStateOf(false) }
    var showEffectsPanel by remember { mutableStateOf(false) }
    var selectedEffect by remember {
        val savedId = prefs.getString(KEY_CINEMATIC_EFFECT, CinematicEffect.ORIGINAL.id)
        mutableStateOf(CinematicEffect.byId(savedId))
    }

    val activeXmlLabel = remember(xmlProfiles, advancedConfig.activeXmlProfileId) {
        xmlProfiles.firstOrNull { it.id == advancedConfig.activeXmlProfileId }?.name
    }

    LaunchedEffect(showSettings) {
        if (!showSettings) {
            val aiPrefs = context.getSharedPreferences(PREFS_AI, Context.MODE_PRIVATE)
            aiAutoDownload = aiPrefs.getBoolean(KEY_AI_AUTO_DOWNLOAD, false)
            isSrModelInstalled = checkSrModelInstalled()
            xmlProfiles = XmlProfileManager.listProfiles(context)
        }
    }

    LaunchedEffect(
        useFrontCamera,
        cameraMode,
        flashMode,
        manualExposureEnabled,
        manualIso,
        manualShutterMs,
        showSettings,
        rawRebindTrigger
    ) {
        if (showSettings && manualExposureEnabled) return@LaunchedEffect
        val activeCaps = sensorCaps ?: CameraCapabilities.inspect(context, useFrontCamera)
        val clampedIso = activeCaps?.isoRange?.let { manualIso.coerceIn(it.lower, it.upper) } ?: manualIso
        val shutterNs = (manualShutterMs * 1_000_000f).toLong().let { rawNs ->
            activeCaps?.exposureTimeRangeNs?.let { rawNs.coerceIn(it.lower, it.upper) } ?: rawNs
        }
        cameraController.bind(
            lifecycleOwner = lifecycleOwner,
            previewView = previewView,
            useFrontCamera = useFrontCamera,
            cameraMode = cameraMode,
            flashMode = flashMode,
            exposureCompNormalized = exposureCompNormalized,
            manualExposureEnabled = manualExposureEnabled,
            manualIso = clampedIso,
            manualShutterNs = shutterNs,
            onCapabilitiesReady = { caps -> sensorCaps = caps },
            onAnalysisFrame = { frame ->
                val m = frame.sceneMetrics
                latestSceneMetrics = m

                if (advancedConfig.compositionAssistantEnabled) {
                    val (nextTrack, coachMsg) = CompositionAssistant.evaluate(
                        detectedBox = frame.box,
                        detectedLabel = frame.label,
                        metrics = m,
                        rollDegrees = rollDegrees,
                        currentZoom = currentZoom,
                        previousState = subjectState
                    )
                    subjectState = nextTrack
                    coachState = CompositionCoachState(suggestion = coachMsg)
                } else if (subjectState.isTracking && !subjectState.isManualOverride) {
                    subjectState = SubjectTrackState()
                }

                if (advancedConfig.showFocusPeaking || advancedConfig.showZebraClipping || advancedConfig.aiSceneRecognitionEnabled) {
                    val bins = FloatArray(24)
                    val centerIdx = ((m.averageLuma / 255f) * 23f).toInt().coerceIn(0, 23)
                    val topIdx = ((m.topLuma / 255f) * 23f).toInt().coerceIn(0, 23)
                    val botIdx = ((m.bottomLuma / 255f) * 23f).toInt().coerceIn(0, 23)
                    for (i in 0 until 24) {
                        val dc = kotlin.math.abs(i - centerIdx)
                        val dt = kotlin.math.abs(i - topIdx)
                        val db = kotlin.math.abs(i - botIdx)
                        bins[i] = (
                            kotlin.math.exp(-(dc * dc) / 14f) * 0.65f +
                                kotlin.math.exp(-(dt * dt) / 10f) * 0.25f +
                                kotlin.math.exp(-(db * db) / 10f) * 0.25f
                            )
                    }
                    val hiClip = ((maxOf(m.averageLuma, m.topLuma) - 200f) / 55f * 35f).coerceIn(0f, 100f)
                    val shClip = ((55f - minOf(m.averageLuma, m.bottomLuma)) / 55f * 35f).coerceIn(0f, 100f)
                    val sceneCategory = OnDeviceAiEngine.classifyFromMetrics(
                        averageLuma = m.averageLuma,
                        blueSkyRatio = m.blueSkyRatio,
                        greenRatio = m.greenRatio,
                        topLuma = m.topLuma,
                        bottomLuma = m.bottomLuma
                    )
                    proTelemetry = ProTelemetry(
                        lumaHistogram = bins,
                        highlightClipPercent = hiClip,
                        shadowClipPercent = shClip,
                        sceneLabel = sceneCategory.label,
                        focusPeakingActive = advancedConfig.showFocusPeaking && m.averageLuma in 25f..240f
                    )
                }
            },
            onZoomRangeReady = { minZ, maxZ ->
                minZoom = minZ
                maxZoom = maxZ
                currentZoom = currentZoom.coerceIn(minZ, maxZ)
                if (!manualExposureEnabled && exposureCompNormalized != 0f) {
                    cameraController.setExposureCompensationNormalized(exposureCompNormalized)
                }
            }
        )
    }

    DisposableEffect(Unit) {
        horizonSensor.start { roll -> rollDegrees = roll }
        onDispose {
            horizonSensor.stop()
            cameraController.release()
        }
    }

    LaunchedEffect(captureState) {
        if (captureState is CaptureProgressState.RecordingVideo) {
            while (captureState is CaptureProgressState.RecordingVideo) {
                delay(1000L)
                val current = captureState as? CaptureProgressState.RecordingVideo ?: break
                captureState = CaptureProgressState.RecordingVideo(current.elapsedSeconds + 1)
            }
        }
    }

    fun toggleHdrScape() {
        val next = advancedConfig.copy(hdrScapeEnabled = !advancedConfig.hdrScapeEnabled)
        advancedConfig = next
        AdvancedCompPhotoConfig.save(prefs, next)
        val msg = if (next.hdrScapeEnabled) "HDR Scape ativado" else "HDR Scape desativado"
        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
    }

    fun cycleFlash() {
        val entries = FlashMode.entries
        flashMode = entries[(flashMode.ordinal + 1) % entries.size]
        prefs.edit().putString(KEY_FLASH_MODE, flashMode.name).apply()
        cameraController.setFlashMode(flashMode)
    }

    fun cycleTimer() {
        val entries = TimerMode.entries
        timerMode = entries[(timerMode.ordinal + 1) % entries.size]
        prefs.edit().putString(KEY_TIMER_MODE, timerMode.name).apply()
    }

    fun handleShutterClick() {
        if (cameraMode == CameraMode.VIDEO) {
            if (captureState is CaptureProgressState.RecordingVideo) {
                cameraController.stopVideoRecording()
                captureState = CaptureProgressState.Idle
            } else if (captureState is CaptureProgressState.Idle) {
                val started = cameraController.startVideoRecording(
                    onVideoSaved = { uri ->
                        if (uri != null) {
                            lastPhoto = CapturedPhoto(
                                uri = uri,
                                frameCount = 1,
                                timestampMillis = System.currentTimeMillis(),
                                isVideo = true,
                                modeLabel = "Vídeo"
                            )
                            Toast.makeText(context, "Vídeo salvo em Movies/LuminaCam", Toast.LENGTH_SHORT).show()
                        }
                        captureState = CaptureProgressState.Idle
                    },
                    onError = { err ->
                        Toast.makeText(context, err, Toast.LENGTH_SHORT).show()
                        captureState = CaptureProgressState.Idle
                    }
                )
                if (started) {
                    captureState = CaptureProgressState.RecordingVideo(0)
                }
            }
            return
        }

        if (captureState !is CaptureProgressState.Idle) return

        if (cameraMode == CameraMode.PANORAMA) {
            scope.launch {
                val totalSteps = 5
                val panoFrames = mutableListOf<Bitmap>()
                for (step in 1..totalSteps) {
                    captureState = CaptureProgressState.CapturingPanorama(step, totalSteps)
                    cameraController.capturePreviewBitmap()?.let { panoFrames.add(it) }
                    if (step < totalSteps) delay(650L)
                }
                captureState = CaptureProgressState.ProcessingPhoto("Montando panorama...")
                val savedUri = MultiFramePhotoProcessor.stitchPanoramaAndSave(context, panoFrames)
                panoFrames.forEach { if (!it.isRecycled) it.recycle() }
                if (savedUri != null) {
                    lastPhoto = CapturedPhoto(
                        uri = savedUri,
                        frameCount = totalSteps,
                        timestampMillis = System.currentTimeMillis(),
                        modeLabel = "Panorama"
                    )
                    Toast.makeText(context, "Panorama salvo na Galeria", Toast.LENGTH_SHORT).show()
                }
                captureState = CaptureProgressState.Idle
            }
            return
        }

        scope.launch {
            if (timerMode.seconds > 0) {
                for (sec in timerMode.seconds downTo 1) {
                    captureState = CaptureProgressState.Countdown(sec)
                    delay(1000L)
                }
            }

            // Prioridade para qualidade fotográfica e alinhamento sub-pixel em zoom >= 1.5x ou fusão ativa
            val shouldUseBurst = currentZoom >= 1.5f || advancedConfig.requiresExtraFrames
            if (!shouldUseBurst) {
                val singleFile = if (smartAntiBlurEnabled) {
                    captureState = CaptureProgressState.CapturingFrames(0, 3, "Captura inteligente")
                    cameraController.captureSmartSharpestFile(frameCount = 3) { done, total ->
                        captureState = CaptureProgressState.CapturingFrames(done, total, "Captura inteligente")
                    }
                } else {
                    captureState = CaptureProgressState.CapturingFrames(1, 1, "Capturando foto")
                    cameraController.captureSingleHighResFile()
                }
                if (singleFile != null) {
                    captureState = CaptureProgressState.ProcessingPhoto("Processando imagem...")
                    val savedUri = MultiFramePhotoProcessor.processAndSave(
                        context = context,
                        frameFiles = listOf(singleFile),
                        cameraMode = cameraMode,
                        aspectRatioMode = aspectRatio,
                        isFrontCamera = useFrontCamera,
                        libPatcher = libPatcher,
                        zoomRatio = currentZoom,
                        themeFilter = themeFilter,
                        advancedConfig = advancedConfig,
                        cinematicEffect = selectedEffect,
                        onProgress = { stage ->
                            captureState = CaptureProgressState.ProcessingPhoto(stage)
                        },
                        autoDownloadAuthorized = aiAutoDownload
                    )
                    if (savedUri != null) {
                        val modeLabel = buildString {
                            append(if (cameraMode == CameraMode.PORTRAIT) "Retrato" else "Foto")
                            if (advancedConfig.hdrScapeEnabled) append(" • HDR Scape")
                        }
                        lastPhoto = CapturedPhoto(
                            uri = savedUri,
                            frameCount = 1,
                            timestampMillis = System.currentTimeMillis(),
                            modeLabel = modeLabel
                        )
                        Toast.makeText(context, "Foto salva na Galeria", Toast.LENGTH_SHORT).show()
                    }
                }
                captureState = CaptureProgressState.Idle
            } else {
                val plannedFrames = if (currentZoom >= 2.0f) 6 else 4
                val capLabel = "Capturando quadros"
                captureState = CaptureProgressState.CapturingFrames(0, plannedFrames, capLabel)
                val burstFiles = cameraController.captureAdvancedBurstFiles(
                    frameCount = plannedFrames
                ) { captured, total ->
                    captureState = CaptureProgressState.CapturingFrames(captured, total, capLabel)
                }
                if (burstFiles.isEmpty()) {
                    captureState = CaptureProgressState.Error("Falha ao capturar foto")
                    delay(1500L)
                    captureState = CaptureProgressState.Idle
                    return@launch
                }
                captureState = CaptureProgressState.ProcessingPhoto("Alinhando e fundindo quadros...")
                val savedUri = MultiFramePhotoProcessor.processAndSave(
                    context = context,
                    frameFiles = burstFiles,
                    cameraMode = cameraMode,
                    aspectRatioMode = aspectRatio,
                    isFrontCamera = useFrontCamera,
                    libPatcher = libPatcher,
                    zoomRatio = currentZoom,
                    themeFilter = themeFilter,
                    advancedConfig = advancedConfig,
                    cinematicEffect = selectedEffect,
                    onProgress = { stage -> captureState = CaptureProgressState.ProcessingPhoto(stage) },
                    autoDownloadAuthorized = aiAutoDownload
                )
                if (savedUri != null) {
                    val modeLabel = buildString {
                        append(if (cameraMode == CameraMode.PORTRAIT) "Retrato" else "Foto")
                        if (advancedConfig.hdrScapeEnabled) append(" • HDR Scape")
                    }
                    lastPhoto = CapturedPhoto(
                        uri = savedUri,
                        frameCount = burstFiles.size,
                        timestampMillis = System.currentTimeMillis(),
                        modeLabel = modeLabel
                    )
                    Toast.makeText(context, "Foto salva na Galeria", Toast.LENGTH_SHORT).show()
                }
            }
            captureState = CaptureProgressState.Idle
        }
    }

    // Conteúdo móvel do visor para preservar o PreviewView vivo ao alternar retrato/paisagem/tela dividida
    val movablePreviewSurface = remember {
        movableContentOf {
            AndroidView(
                factory = { previewView },
                modifier = Modifier.fillMaxSize()
            )
        }
    }

    Box(modifier = Modifier.fillMaxSize().background(CameraBlack)) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
        ) {
            val isLandscapeLayout = maxWidth >= maxHeight && maxWidth >= 560.dp

            val viewfinderContainer: @Composable (Modifier) -> Unit = { containerMod ->
                BoxWithConstraints(
                    contentAlignment = Alignment.Center,
                    modifier = containerMod
                ) {
                    val containerRatio = if (maxHeight.value > 0f) maxWidth.value / maxHeight.value else 1f
                    val targetRatio = if (isLandscapeLayout) {
                        if (aspectRatio.ratio < 1f) 1f / aspectRatio.ratio else aspectRatio.ratio
                    } else {
                        aspectRatio.ratio
                    }
                    val fitModifier = if (containerRatio > targetRatio) {
                        Modifier
                            .fillMaxHeight()
                            .aspectRatio(targetRatio)
                    } else {
                        Modifier
                            .fillMaxWidth()
                            .aspectRatio(targetRatio)
                    }
                    Box(
                        modifier = fitModifier
                            .clip(RoundedCornerShape(18.dp))
                            .background(Color(0xFF0A0A0C))
                            .border(
                                width = 1.dp,
                                color = Color.White.copy(alpha = 0.06f),
                                shape = RoundedCornerShape(18.dp)
                            )
                    ) {
                        movablePreviewSurface()

                        ViewfinderOverlays(
                            showGrid = showGrid,
                            rollDegrees = rollDegrees,
                            cameraMode = cameraMode,
                            captureState = captureState,
                            subjectState = if (advancedConfig.compositionAssistantEnabled) subjectState else SubjectTrackState(),
                            currentZoom = currentZoom,
                            minZoom = minZoom,
                            maxZoom = maxZoom,
                            exposureCompNormalized = exposureCompNormalized,
                            onExposureChange = { ev ->
                                exposureCompNormalized = ev
                                prefs.edit().putFloat(KEY_EXPOSURE_COMP, ev).apply()
                                cameraController.setExposureCompensationNormalized(ev)
                            },
                            onLockFocus = { nx, ny ->
                                cameraController.focusAt(nx, ny, lockAeAf = true)
                            },
                            onUnlockFocus = {
                                cameraController.unlockFocusAndMetering()
                            },
                            onTapToFocusOrMark = { nx, ny ->
                                cameraController.focusAt(nx, ny, lockAeAf = false)
                            },
                            onAdjustBox = { newBox ->
                                val analysis = LocalCompositionAnalyzer.analyze(
                                    box = newBox,
                                    subjectLabel = subjectState.label,
                                    metrics = latestSceneMetrics,
                                    cameraMode = cameraMode,
                                    currentZoom = currentZoom,
                                    isLandscapeTarget = subjectState.isLandscapeTarget
                                )
                                subjectState = subjectState.copy(
                                    isTracking = true,
                                    isManualOverride = true,
                                    box = newBox,
                                    targetFocalPoint = LocalCompositionAnalyzer.fixedCenterPoint,
                                    isAligned = analysis.isAligned,
                                    suggestedZoom = analysis.suggestedZoom
                                )
                                coachState = coachState.copy(suggestion = analysis.suggestion)
                            },
                            onSelectZoom = { zoom ->
                                currentZoom = zoom
                                cameraController.setZoomRatio(zoom)
                            }
                        )

                        val overlayArgb = advancedConfig.photographicStyle.previewOverlayArgb
                        if (overlayArgb != 0L && advancedConfig.styleIntensity > 0.05f) {
                            val baseColor = Color(overlayArgb)
                            val scaledAlpha = (baseColor.alpha * advancedConfig.styleIntensity.coerceIn(0f, 1.5f)).coerceIn(0f, 0.28f)
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(baseColor.copy(alpha = scaledAlpha))
                            )
                        }

                        ProViewfinderHud(
                            showHistogram = false,
                            showZebraClipping = advancedConfig.showZebraClipping,
                            showFocusPeaking = advancedConfig.showFocusPeaking,
                            showSceneBadge = advancedConfig.aiSceneRecognitionEnabled,
                            hdrScapeActive = advancedConfig.hdrScapeEnabled,
                            superResModelReady = advancedConfig.aiSuperResEnabled && isSrModelInstalled,
                            activeXmlLabel = activeXmlLabel,
                            telemetry = proTelemetry
                        )

                        val countdown = captureState as? CaptureProgressState.Countdown
                        if (countdown != null) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(Color.Black.copy(alpha = 0.3f))
                            ) {
                                Text(
                                    text = countdown.remainingSeconds.toString(),
                                    color = AccentBlue,
                                    fontSize = 68.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }

                        // Em modo paisagem, mostra status/sugestão como pill flutuante no rodapé do visor
                        if (isLandscapeLayout && captureState !is CaptureProgressState.Idle) {
                            Box(
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .padding(bottom = 58.dp, start = 16.dp, end = 16.dp)
                                    .clip(RoundedCornerShape(16.dp))
                                    .background(OverlayPillDark)
                                    .padding(horizontal = 10.dp, vertical = 4.dp)
                            ) {
                                AiCoachSuggestionBar(
                                    coachState = coachState,
                                    captureState = captureState
                                )
                            }
                        }
                    }
                }
            }

            if (isLandscapeLayout) {
                // Layout de estúdio adaptativo em 3 colunas (paisagem / tablets / tela dividida larga)
                Row(
                    modifier = Modifier.fillMaxSize(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    LandscapeLeftControlRail(
                        aspectRatio = aspectRatio,
                        flashMode = flashMode,
                        timerMode = timerMode,
                        hdrScapeEnabled = advancedConfig.hdrScapeEnabled,
                        hasActiveEffect = selectedEffect != CinematicEffect.ORIGINAL,
                        onSelectAspectRatio = {
                            aspectRatio = it
                            prefs.edit().putString(KEY_ASPECT_RATIO, it.name).apply()
                        },
                        onCycleFlash = ::cycleFlash,
                        onCycleTimer = ::cycleTimer,
                        onToggleHdrScape = ::toggleHdrScape,
                        onOpenEffectsPanel = { showEffectsPanel = !showEffectsPanel },
                        onOpenSettings = { showSettings = true }
                    )

                    viewfinderContainer(
                        Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .padding(vertical = 8.dp, horizontal = 4.dp)
                    )

                    LandscapeRightShutterRail(
                        cameraMode = cameraMode,
                        lastPhoto = lastPhoto,
                        captureState = captureState,
                        hasManualBox = subjectState.isManualOverride,
                        onSelectMode = { mode ->
                            if (captureState is CaptureProgressState.Idle) {
                                cameraMode = mode
                            }
                        },
                        onOpenLastPhoto = { if (lastPhoto != null) showPhotoPreview = true },
                        onShutterClick = { handleShutterClick() },
                        onSecondaryActionClick = {
                            if (subjectState.isManualOverride) {
                                subjectState = SubjectTrackState()
                            } else {
                                useFrontCamera = !useFrontCamera
                            }
                        }
                    )
                }
            } else {
                // Layout vertical clássico modernizado (retrato / tela dividida estreita)
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxSize()
                ) {
                    CameraTopBar(
                        aspectRatio = aspectRatio,
                        flashMode = flashMode,
                        hdrScapeEnabled = advancedConfig.hdrScapeEnabled,
                        activeXmlLabel = activeXmlLabel,
                        onSelectAspectRatio = {
                            aspectRatio = it
                            prefs.edit().putString(KEY_ASPECT_RATIO, it.name).apply()
                        },
                        onCycleFlash = ::cycleFlash,
                        onToggleHdrScape = ::toggleHdrScape,
                        onOpenSettings = { showSettings = true }
                    )

                    viewfinderContainer(
                        Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp, vertical = 2.dp)
                    )

                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 2.dp, bottom = 6.dp)
                    ) {
                        AiCoachSuggestionBar(
                            coachState = coachState,
                            captureState = captureState
                        )

                        CameraModeSelectorRow(
                            selectedMode = cameraMode,
                            onSelectMode = { mode ->
                                if (captureState is CaptureProgressState.Idle) {
                                    cameraMode = mode
                                }
                            }
                        )

                        QuickActionRow(
                            timerMode = timerMode,
                            hasActiveEffect = selectedEffect != CinematicEffect.ORIGINAL,
                            onCycleTimer = ::cycleTimer,
                            onOpenEffectsPanel = { showEffectsPanel = !showEffectsPanel },
                            onFlipCamera = { useFrontCamera = !useFrontCamera }
                        )

                        ShutterControlRow(
                            cameraMode = cameraMode,
                            lastPhoto = lastPhoto,
                            captureState = captureState,
                            hasManualBox = subjectState.isManualOverride,
                            onOpenLastPhoto = {
                                if (lastPhoto != null) showPhotoPreview = true
                            },
                            onShutterClick = { handleShutterClick() },
                            onSecondaryActionClick = {
                                if (subjectState.isManualOverride) {
                                    subjectState = SubjectTrackState()
                                } else {
                                    useFrontCamera = !useFrontCamera
                                }
                            }
                        )
                    }
                }
            }
        }

        CinematicEffectPanel(
            visible = showEffectsPanel,
            selectedEffect = selectedEffect,
            onSelectEffect = { fx ->
                selectedEffect = fx
                prefs.edit().putString(KEY_CINEMATIC_EFFECT, fx.id).apply()
            },
            onDismiss = { showEffectsPanel = false },
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
        )
    }

    if (showSettings) {
        Dialog(
            onDismissRequest = { showSettings = false },
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            CameraSettingsScreen(
                context = context,
                config = advancedConfig,
                libPatcher = libPatcher,
                sensorCaps = sensorCaps,
                xmlProfiles = xmlProfiles,
                aspectRatio = aspectRatio,
                onSelectAspectRatio = {
                    aspectRatio = it
                    prefs.edit().putString(KEY_ASPECT_RATIO, it.name).apply()
                },
                isFrontCamera = useFrontCamera,
                showGrid = showGrid,
                onToggleGrid = { enabled ->
                    showGrid = enabled
                    prefs.edit().putBoolean(KEY_SHOW_GRID, enabled).apply()
                },
                smartAntiBlurEnabled = smartAntiBlurEnabled,
                onToggleSmartAntiBlur = { enabled ->
                    smartAntiBlurEnabled = enabled
                    prefs.edit().putBoolean(KEY_SMART_ANTI_BLUR, enabled).apply()
                },
                exposureCompNormalized = exposureCompNormalized,
                onExposureCompChange = { ev ->
                    exposureCompNormalized = ev
                    prefs.edit().putFloat(KEY_EXPOSURE_COMP, ev).apply()
                    cameraController.setExposureCompensationNormalized(ev)
                },
                manualExposureEnabled = manualExposureEnabled,
                onToggleManualExposure = { enabled ->
                    manualExposureEnabled = enabled
                    prefs.edit().putBoolean(KEY_MANUAL_EXP_ENABLED, enabled).apply()
                },
                manualIso = manualIso,
                onManualIsoChange = { iso ->
                    manualIso = iso
                    prefs.edit().putInt(KEY_MANUAL_ISO, iso).apply()
                },
                manualShutterMs = manualShutterMs,
                onManualShutterChange = { ms ->
                    manualShutterMs = ms
                    prefs.edit().putFloat(KEY_MANUAL_SHUTTER_MS, ms).apply()
                },
                rootCameraEnabled = rootCameraEnabled,
                rootStatus = rootStatus,
                onToggleRootCamera = { enabled ->
                    rootCameraEnabled = enabled
                    prefs.edit().putBoolean(KEY_ROOT_CAMERA_ENABLED, enabled).apply()
                },
                onUpdateConfig = { updated ->
                    advancedConfig = updated
                    AdvancedCompPhotoConfig.save(prefs, updated)
                },
                onUpdateLibPatcher = { updated ->
                    libPatcher = updated
                    LibPatcherConfig.save(prefs, useFrontCamera, updated)
                },
                onResetLibPatcher = {
                    val reset = if (useFrontCamera) LibPatcherConfig.defaultForFront() else LibPatcherConfig.defaultForBack()
                    libPatcher = reset
                    LibPatcherConfig.save(prefs, useFrontCamera, reset)
                    Toast.makeText(context, "Lib Patcher restaurado", Toast.LENGTH_SHORT).show()
                },
                onApplyXmlProfile = { profile ->
                    val nextAdv = profile.applyToAdvancedConfig(advancedConfig)
                    advancedConfig = nextAdv
                    AdvancedCompPhotoConfig.save(prefs, nextAdv)

                    val nextLib = profile.applyToLibPatcher(libPatcher)
                    libPatcher = nextLib
                    LibPatcherConfig.save(prefs, useFrontCamera, nextLib)

                    // Aplica exposição do XML ao vivo no visor/sensor sem reiniciar
                    val nextEv = (profile.exposureEv / 2.0f).coerceIn(-1f, 1f)
                    exposureCompNormalized = nextEv
                    prefs.edit().putFloat(KEY_EXPOSURE_COMP, nextEv).apply()
                    if (!manualExposureEnabled) {
                        cameraController.setExposureCompensationNormalized(nextEv)
                    }
                },
                onRefreshXmlProfiles = { updatedList ->
                    xmlProfiles = updatedList
                },
                onRestoreFactoryDefaults = {
                    val defaultAdv = AdvancedCompPhotoConfig()
                    advancedConfig = defaultAdv
                    AdvancedCompPhotoConfig.save(prefs, defaultAdv)

                    val defaultLib = if (useFrontCamera) LibPatcherConfig.defaultForFront() else LibPatcherConfig.defaultForBack()
                    libPatcher = defaultLib
                    LibPatcherConfig.save(prefs, useFrontCamera, defaultLib)

                    exposureCompNormalized = 0f
                    prefs.edit().putFloat(KEY_EXPOSURE_COMP, 0f).apply()
                    if (!manualExposureEnabled) {
                        cameraController.setExposureCompensationNormalized(0f)
                    }
                    xmlProfiles = XmlProfileManager.listProfiles(context)
                    Toast.makeText(context, "Configurações padrão restauradas", Toast.LENGTH_SHORT).show()
                },
                onModelStateChanged = {
                    isSrModelInstalled = checkSrModelInstalled()
                },
                onDismiss = { showSettings = false }
            )
        }
    }

    val previewPhoto = lastPhoto
    if (showPhotoPreview && previewPhoto != null) {
        PhotoPreviewDialog(
            photo = previewPhoto,
            onPhotoUpdated = { updated -> lastPhoto = updated },
            onPhotoDeleted = {
                lastPhoto = null
                showPhotoPreview = false
            },
            onDismiss = { showPhotoPreview = false }
        )
    }
}

@Composable
private fun LandscapeLeftControlRail(
    aspectRatio: AspectRatioMode,
    flashMode: FlashMode,
    timerMode: TimerMode,
    hdrScapeEnabled: Boolean,
    hasActiveEffect: Boolean,
    onSelectAspectRatio: (AspectRatioMode) -> Unit,
    onCycleFlash: () -> Unit,
    onCycleTimer: () -> Unit,
    onToggleHdrScape: () -> Unit,
    onOpenEffectsPanel: () -> Unit,
    onOpenSettings: () -> Unit
) {
    var showRatioMenu by remember { mutableStateOf(false) }

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.SpaceEvenly,
        modifier = Modifier
            .fillMaxHeight()
            .width(68.dp)
            .verticalScroll(rememberScrollState())
            .padding(vertical = 8.dp)
    ) {
        IconButton(onClick = onOpenSettings, modifier = Modifier.testTag("landscape_settings_button")) {
            Icon(
                imageVector = Icons.Rounded.Settings,
                contentDescription = "Configurações",
                tint = TextPrimary,
                modifier = Modifier.size(22.dp)
            )
        }

        IconButton(onClick = onCycleFlash) {
            val flashIcon = when (flashMode) {
                FlashMode.OFF -> Icons.Rounded.FlashOff
                FlashMode.AUTO -> Icons.Rounded.FlashAuto
                FlashMode.ON -> Icons.Rounded.FlashOn
            }
            Icon(
                imageVector = flashIcon,
                contentDescription = "Flash: ${flashMode.label}",
                tint = if (flashMode == FlashMode.ON) AccentBlue else TextPrimary,
                modifier = Modifier.size(21.dp)
            )
        }

        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .minimumInteractiveComponentSize()
                .clip(RoundedCornerShape(12.dp))
                .background(if (hdrScapeEnabled) CameraBlueDark else CameraSurfaceElevated.copy(alpha = 0.55f))
                .border(
                    width = 1.dp,
                    color = if (hdrScapeEnabled) AccentBlue.copy(alpha = 0.65f) else Color.White.copy(alpha = 0.08f),
                    shape = RoundedCornerShape(12.dp)
                )
                .clickable { onToggleHdrScape() }
                .padding(horizontal = 8.dp, vertical = 7.dp)
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(
                    imageVector = Icons.Rounded.HdrStrong,
                    contentDescription = "Alternar HDR Scape",
                    tint = if (hdrScapeEnabled) AccentBlueLight else TextSecondary,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = "HDR",
                    color = if (hdrScapeEnabled) AccentBlueLight else TextPrimary,
                    fontSize = 9.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }

        Box {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .clip(RoundedCornerShape(12.dp))
                    .background(CameraSurfaceElevated.copy(alpha = 0.7f))
                    .clickable { showRatioMenu = true }
                    .padding(horizontal = 8.dp, vertical = 7.dp)
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(
                        imageVector = Icons.Rounded.CropPortrait,
                        contentDescription = "Proporção",
                        tint = TextPrimary,
                        modifier = Modifier.size(15.dp)
                    )
                    Text(
                        text = aspectRatio.label,
                        color = TextPrimary,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
            DropdownMenu(
                expanded = showRatioMenu,
                onDismissRequest = { showRatioMenu = false },
                modifier = Modifier.background(CameraSurfaceElevated)
            ) {
                AspectRatioMode.entries.forEach { mode ->
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = mode.label,
                                color = if (mode == aspectRatio) AccentBlue else TextPrimary,
                                fontWeight = if (mode == aspectRatio) FontWeight.Bold else FontWeight.Normal
                            )
                        },
                        onClick = {
                            onSelectAspectRatio(mode)
                            showRatioMenu = false
                        }
                    )
                }
            }
        }

        IconButton(onClick = onCycleTimer) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(
                    imageVector = Icons.Rounded.Timer,
                    contentDescription = "Temporizador",
                    tint = if (timerMode != TimerMode.OFF) AccentBlue else TextPrimary,
                    modifier = Modifier.size(20.dp)
                )
                if (timerMode != TimerMode.OFF) {
                    Text(
                        text = timerMode.label,
                        color = AccentBlue,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }

        IconButton(onClick = onOpenEffectsPanel) {
            Icon(
                imageVector = Icons.Rounded.Palette,
                contentDescription = "Efeitos fotográficos",
                tint = if (hasActiveEffect) AccentBlueLight else TextPrimary,
                modifier = Modifier.size(21.dp)
            )
        }
    }
}

@Composable
private fun LandscapeRightShutterRail(
    cameraMode: CameraMode,
    lastPhoto: CapturedPhoto?,
    captureState: CaptureProgressState,
    hasManualBox: Boolean,
    onSelectMode: (CameraMode) -> Unit,
    onOpenLastPhoto: () -> Unit,
    onShutterClick: () -> Unit,
    onSecondaryActionClick: () -> Unit
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier
            .fillMaxHeight()
            .width(116.dp)
            .padding(vertical = 12.dp, horizontal = 6.dp)
    ) {
        // Seletor vertical compacto de modos
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            CameraMode.entries.forEach { mode ->
                val selected = mode == cameraMode
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .clip(RoundedCornerShape(14.dp))
                        .background(if (selected) CameraBlueDark.copy(alpha = 0.85f) else Color.Transparent)
                        .clickable { onSelectMode(mode) }
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = mode.label,
                        color = if (selected) AccentBlueLight else TextSecondary,
                        fontSize = 11.sp,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        ShutterButtonCore(
            cameraMode = cameraMode,
            captureState = captureState,
            onClick = onShutterClick
        )

        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            PhotoThumbnailButton(
                lastPhoto = lastPhoto,
                onClick = onOpenLastPhoto
            )
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(CameraSurfaceElevated)
                    .clickable { onSecondaryActionClick() }
            ) {
                Icon(
                    imageVector = if (hasManualBox) Icons.Rounded.Close else Icons.Rounded.FlipCameraAndroid,
                    contentDescription = if (hasManualBox) "Limpar seleção" else "Trocar câmera",
                    tint = TextPrimary,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }
}
