package com.luminacam.app.ui

import android.content.Context
import android.graphics.Bitmap
import android.widget.Toast
import android.view.Surface
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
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
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CropPortrait
import androidx.compose.material.icons.rounded.FlashAuto
import androidx.compose.material.icons.rounded.FlashOff
import androidx.compose.material.icons.rounded.FlashOn
import androidx.compose.material.icons.rounded.FlipCameraAndroid
import androidx.compose.material.icons.rounded.GridOn
import androidx.compose.material.icons.rounded.HdrStrong
import androidx.compose.material.icons.rounded.RawOn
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
import androidx.compose.ui.platform.LocalView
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
import com.luminacam.app.ai.OnDeviceAiEngine
import com.luminacam.app.camera.CameraCapabilities
import com.luminacam.app.camera.CameraController
import com.luminacam.app.camera.CameraHardwareFeedback
import com.luminacam.app.camera.CameraSettingsState
import com.luminacam.app.camera.ExposureControlMode
import com.luminacam.app.camera.FocusControlMode
import com.luminacam.app.camera.HorizonSensor
import com.luminacam.app.camera.RawCaptureOutcome
import com.luminacam.app.camera.RootCameraStatus
import com.luminacam.app.camera.RootCameraTuner
import com.luminacam.app.camera.SmartRawCaptureEngine
import com.luminacam.app.camera.WhiteBalanceControlMode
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
import com.luminacam.app.ui.components.AiCoachSuggestionBar
import com.luminacam.app.ui.components.CameraModeSelectorRow
import com.luminacam.app.ui.components.CameraTopBar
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
private const val KEY_ASPECT_RATIO = "aspect_ratio"
private const val KEY_FLASH_MODE = "flash_mode"
private const val KEY_TIMER_MODE = "timer_mode"
private const val KEY_SHOW_GRID = "show_grid"
private const val KEY_ROOT_CAMERA_ENABLED = "root_camera_enabled"
private const val KEY_SMART_ANTI_BLUR = "smart_anti_blur_enabled"

@Composable
fun CameraScreen() {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val currentView = LocalView.current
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
    // Fonte única de verdade para modo manual/automático, ISO, obturador, EV, AWB lock e foco
    var cameraSettings by remember { mutableStateOf(CameraSettingsState.load(prefs)) }
    var hardwareFeedback by remember { mutableStateOf(CameraHardwareFeedback()) }
    var rootCameraEnabled by remember { mutableStateOf(prefs.getBoolean(KEY_ROOT_CAMERA_ENABLED, false)) }
    var rootStatus by remember { mutableStateOf<RootCameraStatus?>(null) }
    var advancedConfig by remember { mutableStateOf(AdvancedCompPhotoConfig.load(prefs)) }
    var proTelemetry by remember { mutableStateOf(ProTelemetry()) }

    fun updateCameraSettings(transform: CameraSettingsState.() -> CameraSettingsState) {
        val next = cameraSettings.withBump(transform).clampedFor(sensorCaps)
        cameraSettings = next
        CameraSettingsState.save(prefs, next)
        cameraController.applySettingsLive(next)
    }

    LaunchedEffect(rootCameraEnabled, advancedConfig.smartRawCaptureEnabled, useFrontCamera) {
        if (rootCameraEnabled) {
            rootStatus = RootCameraTuner.applyRootCameraTuning(
                freezeActive = false,
                rawCapturePreferred = advancedConfig.smartRawCaptureEnabled
            )
            // Re-inspeciona o sensor após ajustes Root/HAL3 para atualizar detecção RAW real
            CameraCapabilities.inspect(context, useFrontCamera)?.let { sensorCaps = it }
        } else {
            rootStatus = null
        }
    }

    var rawRebindTrigger by remember { mutableIntStateOf(0) }
    var backgroundSavingCount by remember { mutableIntStateOf(0) }
    var showSettings by remember { mutableStateOf(false) }
    var showPhotoPreview by remember { mutableStateOf(false) }

    // Rebind APENAS quando muda lente, modo, flash ou alternância AUTO↔MANUAL.
    // ISO, obturador, EV, trava de foco e trava de AWB são atualizados ao vivo via applySettingsLive()
    // sem derrubar a sessão nem causar resets no HAL3.
    LaunchedEffect(
        useFrontCamera,
        cameraMode,
        flashMode,
        cameraSettings.exposureMode,
        rawRebindTrigger
    ) {
        val activeCaps = sensorCaps ?: CameraCapabilities.inspect(context, useFrontCamera)
        val clampedState = cameraSettings.clampedFor(activeCaps)
        if (clampedState != cameraSettings) {
            cameraSettings = clampedState
        }
        cameraController.bind(
            lifecycleOwner = lifecycleOwner,
            previewView = previewView,
            useFrontCamera = useFrontCamera,
            cameraMode = cameraMode,
            flashMode = flashMode,
            settingsState = clampedState,
            onCapabilitiesReady = { caps -> sensorCaps = caps },
            onHardwareFeedback = { fb -> hardwareFeedback = fb },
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

    fun toggleSmartRaw() {
        val enabling = !advancedConfig.smartRawCaptureEnabled
        if (enabling) {
            val info = SmartRawCaptureEngine.inspectRawSupport(context, useFrontCamera)
            if (!info.isSupported) {
                Toast.makeText(
                    context,
                    "Sensor sem RAW_SENSOR: ${info.statusLabel}",
                    Toast.LENGTH_SHORT
                ).show()
            } else {
                Toast.makeText(
                    context,
                    "Captura Inteligente RAW ativada (${info.width}×${info.height})",
                    Toast.LENGTH_SHORT
                ).show()
            }
        } else {
            Toast.makeText(context, "Captura Inteligente RAW desativada", Toast.LENGTH_SHORT).show()
        }
        val next = advancedConfig.copy(smartRawCaptureEnabled = enabling)
        advancedConfig = next
        AdvancedCompPhotoConfig.save(prefs, next)
    }

    fun toggleHqRendering() {
        val next = advancedConfig.copy(highQualityRenderingEnabled = !advancedConfig.highQualityRenderingEnabled)
        advancedConfig = next
        AdvancedCompPhotoConfig.save(prefs, next)
        val msg = if (next.highQualityRenderingEnabled) {
            "Renderização HQ ativada"
        } else {
            "Renderização HQ desativada"
        }
        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
    }

    fun toggleQuickCapture() {
        val next = advancedConfig.copy(quickCaptureEnabled = !advancedConfig.quickCaptureEnabled)
        advancedConfig = next
        AdvancedCompPhotoConfig.save(prefs, next)
        val msg = if (next.quickCaptureEnabled) {
            "Captura rápida ativada (salva em segundo plano)"
        } else {
            "Captura rápida desativada"
        }
        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
    }

    fun toggleGrid() {
        val next = !showGrid
        showGrid = next
        prefs.edit().putBoolean(KEY_SHOW_GRID, next).apply()
    }

    fun cycleFlash() {
        // Evita rebind e interferência no modo manual ISO/obturador
        if (cameraSettings.isManualExposure) {
            Toast.makeText(
                context,
                "Flash desativado enquanto ISO/obturador manual estiver ativo",
                Toast.LENGTH_SHORT
            ).show()
            return
        }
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

            val snapshotConfig = advancedConfig
            val snapshotLibPatcher = libPatcher
            val snapshotAspectRatio = aspectRatio
            val snapshotFront = useFrontCamera
            val snapshotMode = cameraMode
            val snapshotZoom = currentZoom
            val snapshotTheme = themeFilter
            val snapshotSettings = cameraSettings
            val snapshotCaps = sensorCaps
            val displayRotation = currentView.display?.rotation ?: Surface.ROTATION_0

            // 1. Tenta Captura Inteligente RAW (Camera2 RAW_SENSOR streaming) quando habilitada
            var handledByRaw = false
            if (snapshotConfig.smartRawCaptureEnabled) {
                val rawInfo = SmartRawCaptureEngine.inspectRawSupport(context, snapshotFront)
                if (rawInfo.isSupported) {
                    captureState = CaptureProgressState.CapturingFrames(0, 1, "Liberando sensor para RAW...")
                    cameraController.unbindAndWaitForRelease(settleDelayMs = 240L)
                    val outcome = try {
                        SmartRawCaptureEngine.captureAndFuse(
                            context = context,
                            isFrontCamera = snapshotFront,
                            displayRotation = displayRotation,
                            estimatedMeanLuma = latestSceneMetrics.averageLuma,
                            manualSettings = snapshotSettings,
                            sensorCaps = snapshotCaps,
                            onProgress = { msg ->
                                captureState = CaptureProgressState.CapturingFrames(0, 1, msg)
                            }
                        )
                    } finally {
                        rawRebindTrigger++
                    }

                    when (outcome) {
                        is RawCaptureOutcome.Success -> {
                            val rawResult = outcome.result
                            handledByRaw = true
                            val modeLabel = buildString {
                                append(if (snapshotMode == CameraMode.PORTRAIT) "Retrato" else "Foto")
                                append(" • RAW (${rawResult.framesFused}q) • HEIC")
                                if (snapshotConfig.highQualityRenderingEnabled) append(" • HQ")
                                if (snapshotConfig.hdrScapeEnabled) append(" • HDR")
                            }
                            if (snapshotConfig.quickCaptureEnabled) {
                                captureState = CaptureProgressState.Idle
                                backgroundSavingCount++
                                scope.launch {
                                    try {
                                        val savedUri = MultiFramePhotoProcessor.processFusedRawAndSave(
                                            context = context,
                                            fusedRawBitmap = rawResult.bitmap,
                                            rawExifMeta = rawResult.exifMeta,
                                            cameraMode = snapshotMode,
                                            aspectRatioMode = snapshotAspectRatio,
                                            libPatcher = snapshotLibPatcher,
                                            isFrontCamera = snapshotFront,
                                            zoomRatio = snapshotZoom,
                                            advancedConfig = snapshotConfig
                                        )
                                        if (savedUri != null) {
                                            lastPhoto = CapturedPhoto(
                                                uri = savedUri,
                                                frameCount = rawResult.framesFused,
                                                timestampMillis = System.currentTimeMillis(),
                                                modeLabel = modeLabel
                                            )
                                            Toast.makeText(
                                                context,
                                                "RAW salvo em HEIC (${rawResult.framesFused}/${rawResult.framesCaptured} quadros)",
                                                Toast.LENGTH_SHORT
                                            ).show()
                                        } else {
                                            val err = MultiFramePhotoProcessor.lastSaveError ?: "erro no codificador HEIC"
                                            Toast.makeText(
                                                context,
                                                "Falha ao salvar HEIC: $err",
                                                Toast.LENGTH_LONG
                                            ).show()
                                        }
                                    } finally {
                                        backgroundSavingCount = (backgroundSavingCount - 1).coerceAtLeast(0)
                                    }
                                }
                            } else {
                                captureState = CaptureProgressState.ProcessingPhoto("Finalizando fotografia RAW...")
                                val savedUri = MultiFramePhotoProcessor.processFusedRawAndSave(
                                    context = context,
                                    fusedRawBitmap = rawResult.bitmap,
                                    rawExifMeta = rawResult.exifMeta,
                                    cameraMode = snapshotMode,
                                    aspectRatioMode = snapshotAspectRatio,
                                    libPatcher = snapshotLibPatcher,
                                    isFrontCamera = snapshotFront,
                                    zoomRatio = snapshotZoom,
                                    advancedConfig = snapshotConfig,
                                    onProgress = { stage ->
                                        captureState = CaptureProgressState.ProcessingPhoto(stage)
                                    }
                                )
                                if (savedUri != null) {
                                    lastPhoto = CapturedPhoto(
                                        uri = savedUri,
                                        frameCount = rawResult.framesFused,
                                        timestampMillis = System.currentTimeMillis(),
                                        modeLabel = modeLabel
                                    )
                                    Toast.makeText(
                                        context,
                                        "RAW salvo em HEIC (${rawResult.framesFused}/${rawResult.framesCaptured} quadros)",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                } else {
                                    val err = MultiFramePhotoProcessor.lastSaveError ?: "erro no codificador HEIC"
                                    Toast.makeText(
                                        context,
                                        "Falha ao salvar HEIC: $err",
                                        Toast.LENGTH_LONG
                                    ).show()
                                }
                                captureState = CaptureProgressState.Idle
                            }
                        }
                        is RawCaptureOutcome.SessionError -> {
                            Toast.makeText(
                                context,
                                "Falha na sessão Camera2 RAW (${outcome.reason}) — usando captura compatível",
                                Toast.LENGTH_LONG
                            ).show()
                            delay(420L)
                        }
                        is RawCaptureOutcome.Unavailable -> {
                            Toast.makeText(
                                context,
                                "RAW indisponível (${outcome.reason}) — usando captura compatível",
                                Toast.LENGTH_LONG
                            ).show()
                            delay(350L)
                        }
                    }
                } else {
                    Toast.makeText(
                        context,
                        "RAW indisponível (${rawInfo.statusLabel}) — usando captura compatível",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }

            if (handledByRaw) return@launch

            // 2. Captura rápida: dispara imediatamente e processa em segundo plano liberando o obturador
            if (snapshotConfig.quickCaptureEnabled) {
                captureState = CaptureProgressState.CapturingFrames(1, 1, "Captura rápida")
                val singleFile = cameraController.captureSingleHighResFile()
                captureState = CaptureProgressState.Idle
                if (singleFile != null) {
                    val modeLabel = buildString {
                        append(if (snapshotMode == CameraMode.PORTRAIT) "Retrato" else "Foto")
                        append(" • Rápida")
                        if (snapshotConfig.highQualityRenderingEnabled) append(" • HQ")
                        if (snapshotConfig.hdrScapeEnabled) append(" • HDR")
                    }
                    backgroundSavingCount++
                    scope.launch {
                        try {
                            val savedUri = MultiFramePhotoProcessor.processAndSave(
                                context = context,
                                frameFiles = listOf(singleFile),
                                cameraMode = snapshotMode,
                                aspectRatioMode = snapshotAspectRatio,
                                isFrontCamera = snapshotFront,
                                libPatcher = snapshotLibPatcher,
                                zoomRatio = snapshotZoom,
                                themeFilter = snapshotTheme,
                                advancedConfig = snapshotConfig,
                                cinematicEffect = CinematicEffect.ORIGINAL,
                                autoDownloadAuthorized = false
                            )
                            if (savedUri != null) {
                                lastPhoto = CapturedPhoto(
                                    uri = savedUri,
                                    frameCount = 1,
                                    timestampMillis = System.currentTimeMillis(),
                                    modeLabel = modeLabel
                                )
                                Toast.makeText(context, "Foto salva em HEIC na Galeria", Toast.LENGTH_SHORT).show()
                            } else {
                                val err = MultiFramePhotoProcessor.lastSaveError ?: "erro no codificador HEIC"
                                Toast.makeText(context, "Falha ao salvar HEIC: $err", Toast.LENGTH_LONG).show()
                            }
                        } finally {
                            backgroundSavingCount = (backgroundSavingCount - 1).coerceAtLeast(0)
                        }
                    }
                } else {
                    Toast.makeText(context, "Falha ao capturar foto", Toast.LENGTH_SHORT).show()
                }
                return@launch
            }

            // 3. Fluxo padrão CameraX (captura única, limpeza rápida ou fusão multi-quadro)
            val shouldUseBurst = !snapshotConfig.aiCleanupEnabled &&
                (snapshotZoom >= 1.5f || snapshotConfig.requiresExtraFrames)
            if (!shouldUseBurst) {
                val singleFile = if (!snapshotConfig.aiCleanupEnabled && smartAntiBlurEnabled) {
                    captureState = CaptureProgressState.CapturingFrames(0, 3, "Captura inteligente")
                    cameraController.captureSmartSharpestFile(frameCount = 3) { done, total ->
                        captureState = CaptureProgressState.CapturingFrames(done, total, "Captura inteligente")
                    }
                } else {
                    captureState = CaptureProgressState.CapturingFrames(
                        1,
                        1,
                        if (snapshotConfig.aiCleanupEnabled) "Captura única (Limpeza rápida)" else "Capturando foto"
                    )
                    cameraController.captureSingleHighResFile()
                }
                if (singleFile != null) {
                    captureState = CaptureProgressState.ProcessingPhoto(
                        if (snapshotConfig.aiCleanupEnabled) "Aplicando limpeza rápida..." else "Processando imagem..."
                    )
                    val savedUri = MultiFramePhotoProcessor.processAndSave(
                        context = context,
                        frameFiles = listOf(singleFile),
                        cameraMode = snapshotMode,
                        aspectRatioMode = snapshotAspectRatio,
                        isFrontCamera = snapshotFront,
                        libPatcher = snapshotLibPatcher,
                        zoomRatio = snapshotZoom,
                        themeFilter = snapshotTheme,
                        advancedConfig = snapshotConfig,
                        cinematicEffect = CinematicEffect.ORIGINAL,
                        onProgress = { stage ->
                            captureState = CaptureProgressState.ProcessingPhoto(stage)
                        },
                        autoDownloadAuthorized = false
                    )
                    if (savedUri != null) {
                        val modeLabel = buildString {
                            append(if (snapshotMode == CameraMode.PORTRAIT) "Retrato" else "Foto")
                            if (snapshotConfig.highQualityRenderingEnabled) append(" • HQ")
                            if (snapshotConfig.aiCleanupEnabled) append(" • Limpeza")
                            if (snapshotConfig.hdrScapeEnabled) append(" • HDR Scape")
                        }
                        lastPhoto = CapturedPhoto(
                            uri = savedUri,
                            frameCount = 1,
                            timestampMillis = System.currentTimeMillis(),
                            modeLabel = modeLabel
                        )
                        Toast.makeText(context, "Foto salva em HEIC na Galeria", Toast.LENGTH_SHORT).show()
                    } else {
                        val err = MultiFramePhotoProcessor.lastSaveError ?: "erro no codificador HEIC"
                        Toast.makeText(context, "Falha ao salvar HEIC: $err", Toast.LENGTH_LONG).show()
                    }
                }
                captureState = CaptureProgressState.Idle
            } else {
                val plannedFrames = if (snapshotZoom >= 2.0f) 6 else 4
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
                    cameraMode = snapshotMode,
                    aspectRatioMode = snapshotAspectRatio,
                    isFrontCamera = snapshotFront,
                    libPatcher = snapshotLibPatcher,
                    zoomRatio = snapshotZoom,
                    themeFilter = snapshotTheme,
                    advancedConfig = snapshotConfig,
                    cinematicEffect = CinematicEffect.ORIGINAL,
                    onProgress = { stage -> captureState = CaptureProgressState.ProcessingPhoto(stage) },
                    autoDownloadAuthorized = false
                )
                if (savedUri != null) {
                    val modeLabel = buildString {
                        append(if (snapshotMode == CameraMode.PORTRAIT) "Retrato" else "Foto")
                        if (snapshotConfig.highQualityRenderingEnabled) append(" • HQ")
                        if (snapshotConfig.hdrScapeEnabled) append(" • HDR Scape")
                    }
                    lastPhoto = CapturedPhoto(
                        uri = savedUri,
                        frameCount = burstFiles.size,
                        timestampMillis = System.currentTimeMillis(),
                        modeLabel = modeLabel
                    )
                    Toast.makeText(context, "Foto salva em HEIC na Galeria", Toast.LENGTH_SHORT).show()
                } else {
                    val err = MultiFramePhotoProcessor.lastSaveError ?: "erro no codificador HEIC"
                    Toast.makeText(context, "Falha ao salvar HEIC: $err", Toast.LENGTH_LONG).show()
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
                            exposureCompNormalized = cameraSettings.requestedExposureCompNormalized,
                            onExposureChange = { ev ->
                                if (!cameraSettings.isManualExposure) {
                                    updateCameraSettings { copy(requestedExposureCompNormalized = ev) }
                                }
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

                        val manualReadout = if (cameraSettings.isManualExposure) {
                            val shownIso = hardwareFeedback.acceptedIso ?: cameraSettings.requestedIso
                            val shownMs = hardwareFeedback.acceptedShutterMs ?: cameraSettings.requestedShutterMs
                            String.format(java.util.Locale.US, "M • ISO %d • %.1f ms", shownIso, shownMs)
                        } else null

                        ProViewfinderHud(
                            showHistogram = false,
                            showZebraClipping = advancedConfig.showZebraClipping,
                            showFocusPeaking = advancedConfig.showFocusPeaking,
                            showSceneBadge = advancedConfig.aiSceneRecognitionEnabled,
                            hdrScapeActive = advancedConfig.hdrScapeEnabled,
                            aiCleanupActive = advancedConfig.aiCleanupEnabled,
                            smartRawActive = advancedConfig.smartRawCaptureEnabled,
                            hqRenderActive = advancedConfig.highQualityRenderingEnabled,
                            quickCaptureActive = advancedConfig.quickCaptureEnabled,
                            manualExposureActive = cameraSettings.isManualExposure,
                            manualReadoutLabel = manualReadout,
                            telemetry = proTelemetry
                        )

                        if (backgroundSavingCount > 0 && captureState is CaptureProgressState.Idle) {
                            Text(
                                text = "Salvando em segundo plano...",
                                color = AccentBlueLight,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .padding(bottom = 56.dp)
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(OverlayPillDark)
                                    .padding(horizontal = 12.dp, vertical = 5.dp)
                            )
                        }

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
                        showGrid = showGrid,
                        hdrScapeEnabled = advancedConfig.hdrScapeEnabled,
                        smartRawEnabled = advancedConfig.smartRawCaptureEnabled,
                        quickCaptureEnabled = advancedConfig.quickCaptureEnabled,
                        hqRenderingEnabled = advancedConfig.highQualityRenderingEnabled,
                        onSelectAspectRatio = {
                            aspectRatio = it
                            prefs.edit().putString(KEY_ASPECT_RATIO, it.name).apply()
                        },
                        onCycleFlash = ::cycleFlash,
                        onCycleTimer = ::cycleTimer,
                        onToggleGrid = ::toggleGrid,
                        onToggleHdrScape = ::toggleHdrScape,
                        onToggleSmartRaw = ::toggleSmartRaw,
                        onToggleQuickCapture = ::toggleQuickCapture,
                        onToggleHqRendering = ::toggleHqRendering,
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
                        smartRawEnabled = advancedConfig.smartRawCaptureEnabled,
                        quickCaptureEnabled = advancedConfig.quickCaptureEnabled,
                        onSelectAspectRatio = {
                            aspectRatio = it
                            prefs.edit().putString(KEY_ASPECT_RATIO, it.name).apply()
                        },
                        onCycleFlash = ::cycleFlash,
                        onToggleHdrScape = ::toggleHdrScape,
                        onToggleSmartRaw = ::toggleSmartRaw,
                        onToggleQuickCapture = ::toggleQuickCapture,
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
                            showGrid = showGrid,
                            hqRenderingEnabled = advancedConfig.highQualityRenderingEnabled,
                            onCycleTimer = ::cycleTimer,
                            onToggleGrid = ::toggleGrid,
                            onToggleHqRendering = ::toggleHqRendering,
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
                cameraSettings = cameraSettings,
                hardwareFeedback = hardwareFeedback,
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
                onExposureCompChange = { ev ->
                    if (!cameraSettings.isManualExposure) {
                        updateCameraSettings { copy(requestedExposureCompNormalized = ev) }
                    }
                },
                onToggleManualExposure = { enabled ->
                    updateCameraSettings {
                        copy(
                            exposureMode = if (enabled) ExposureControlMode.MANUAL else ExposureControlMode.AUTO
                        )
                    }
                },
                onManualIsoChange = { iso ->
                    updateCameraSettings { copy(requestedIso = iso) }
                },
                onManualShutterChange = { ms ->
                    updateCameraSettings { copy(requestedShutterMs = ms) }
                },
                onToggleAwbLock = { locked ->
                    updateCameraSettings {
                        copy(
                            whiteBalanceMode = if (locked) WhiteBalanceControlMode.LOCKED else WhiteBalanceControlMode.AUTO
                        )
                    }
                },
                onToggleFocusLock = { locked ->
                    updateCameraSettings {
                        copy(
                            focusMode = if (locked) FocusControlMode.MANUAL_LOCK else FocusControlMode.CONTINUOUS_AUTO
                        )
                    }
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
                onRestoreFactoryDefaults = {
                    val defaultAdv = AdvancedCompPhotoConfig()
                    advancedConfig = defaultAdv
                    AdvancedCompPhotoConfig.save(prefs, defaultAdv)

                    val defaultLib = if (useFrontCamera) LibPatcherConfig.defaultForFront() else LibPatcherConfig.defaultForBack()
                    libPatcher = defaultLib
                    LibPatcherConfig.save(prefs, useFrontCamera, defaultLib)

                    updateCameraSettings {
                        CameraSettingsState(stateVersion = this.stateVersion)
                    }
                    Toast.makeText(context, "Configurações padrão restauradas", Toast.LENGTH_SHORT).show()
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
    showGrid: Boolean,
    hdrScapeEnabled: Boolean,
    smartRawEnabled: Boolean,
    quickCaptureEnabled: Boolean,
    hqRenderingEnabled: Boolean,
    onSelectAspectRatio: (AspectRatioMode) -> Unit,
    onCycleFlash: () -> Unit,
    onCycleTimer: () -> Unit,
    onToggleGrid: () -> Unit,
    onToggleHdrScape: () -> Unit,
    onToggleSmartRaw: () -> Unit,
    onToggleQuickCapture: () -> Unit,
    onToggleHqRendering: () -> Unit,
    onOpenSettings: () -> Unit
) {
    var showRatioMenu by remember { mutableStateOf(false) }

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
        modifier = Modifier
            .fillMaxHeight()
            .width(64.dp)
            .verticalScroll(rememberScrollState())
            .padding(vertical = 8.dp)
    ) {
        IconButton(onClick = onOpenSettings, modifier = Modifier.testTag("landscape_settings_button")) {
            Icon(
                imageVector = Icons.Rounded.Settings,
                contentDescription = "Configurações",
                tint = TextPrimary,
                modifier = Modifier.size(21.dp)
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
                tint = if (flashMode == FlashMode.ON) AccentBlueLight else TextPrimary,
                modifier = Modifier.size(20.dp)
            )
        }

        RailTextToggle(
            label = "HDR",
            icon = Icons.Rounded.HdrStrong,
            active = hdrScapeEnabled,
            contentDescription = "Alternar HDR Scape",
            onClick = onToggleHdrScape
        )

        RailTextToggle(
            label = "RAW",
            icon = Icons.Rounded.RawOn,
            active = smartRawEnabled,
            contentDescription = "Alternar Captura Inteligente RAW",
            onClick = onToggleSmartRaw
        )

        RailTextToggle(
            label = "Ráp.",
            icon = Icons.Rounded.Bolt,
            active = quickCaptureEnabled,
            contentDescription = "Alternar Captura Rápida",
            onClick = onToggleQuickCapture
        )

        RailTextToggle(
            label = "HQ",
            icon = null,
            active = hqRenderingEnabled,
            contentDescription = "Alternar Renderização HQ",
            onClick = onToggleHqRendering
        )

        IconButton(onClick = onToggleGrid) {
            Icon(
                imageVector = Icons.Rounded.GridOn,
                contentDescription = if (showGrid) "Ocultar grade" else "Exibir grade",
                tint = if (showGrid) AccentBlueLight else TextSecondary,
                modifier = Modifier.size(19.dp)
            )
        }

        Box {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .clip(RoundedCornerShape(12.dp))
                    .clickable { showRatioMenu = true }
                    .padding(horizontal = 8.dp, vertical = 6.dp)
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
                        fontWeight = FontWeight.Medium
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
                    tint = if (timerMode != TimerMode.OFF) AccentBlueLight else TextPrimary,
                    modifier = Modifier.size(19.dp)
                )
                if (timerMode != TimerMode.OFF) {
                    Text(
                        text = timerMode.label,
                        color = AccentBlueLight,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}

@Composable
private fun RailTextToggle(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector?,
    active: Boolean,
    contentDescription: String,
    onClick: () -> Unit
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .minimumInteractiveComponentSize()
            .clip(RoundedCornerShape(12.dp))
            .background(if (active) CameraBlueDark.copy(alpha = 0.8f) else Color.Transparent)
            .clickable { onClick() }
            .padding(horizontal = 8.dp, vertical = 6.dp)
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = contentDescription,
                    tint = if (active) AccentBlueLight else TextSecondary,
                    modifier = Modifier.size(16.dp)
                )
            }
            Text(
                text = label,
                color = if (active) AccentBlueLight else TextPrimary.copy(alpha = 0.8f),
                fontSize = if (icon == null) 12.sp else 9.sp,
                fontWeight = if (active) FontWeight.Bold else FontWeight.Medium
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
