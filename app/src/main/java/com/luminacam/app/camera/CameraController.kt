package com.luminacam.app.camera

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Range
import android.util.Size
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.extensions.ExtensionMode
import androidx.camera.extensions.ExtensionsManager
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.MediaStoreOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.objects.DetectedObject
import com.google.mlkit.vision.objects.ObjectDetection
import com.google.mlkit.vision.objects.ObjectDetector
import com.google.mlkit.vision.objects.defaults.ObjectDetectorOptions
import com.luminacam.app.ai.LocalCompositionAnalyzer
import com.luminacam.app.model.CameraMode
import com.luminacam.app.model.FlashMode
import com.luminacam.app.model.NormalizedRect
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.math.roundToInt

data class DetectedSubjectFrame(
    val box: NormalizedRect?,
    val label: String,
    val trackingId: Int?,
    val sceneMetrics: LocalCompositionAnalyzer.SceneMetrics
)

class CameraController(private val context: Context) {

    private val cameraScope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private var magiskJob: Job? = null
    private val cameraExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val objectDetector: ObjectDetector by lazy {
        val options = ObjectDetectorOptions.Builder()
            .setDetectorMode(ObjectDetectorOptions.STREAM_MODE)
            .enableClassification()
            .build()
        ObjectDetection.getClient(options)
    }

    private var cameraProvider: ProcessCameraProvider? = null
    private var camera: Camera? = null
    private var imageCapture: ImageCapture? = null
    private var videoCapture: VideoCapture<Recorder>? = null
    private var activeRecording: Recording? = null
    private var previewViewRef: PreviewView? = null
    private var isFrontCamera: Boolean = false
    private var currentFlashMode: FlashMode = FlashMode.OFF
    private var currentSensorCaps: SensorCapabilities? = null
    private var activeSettings: CameraSettingsState = CameraSettingsState()
    private var lastAppliedExposureMode: ExposureControlMode? = null
    private var lastAppliedEvNormalized: Float = Float.NaN
    private var bindGeneration: Long = 0L
    private var lastFeedbackSentMs: Long = 0L
    private var hardwareFeedbackListener: ((CameraHardwareFeedback) -> Unit)? = null

    @Volatile
    private var isProcessingAnalysis = false

    // Zero Shutter Lag buffer - mantém frames recentes para captura instantânea
    private val zslBuffer = ZslBuffer.get(context)
    private var zslEnabled = false
    @Volatile
    private var lastZslFrameTimeMs = 0L

    // Integração Magisk - otimizações de captura
    private val magiskManager = com.luminacam.app.camera.MagiskLifecycleManager.get(context)
    private var magiskInitialized = false

    @OptIn(ExperimentalCamera2Interop::class)
    fun bind(
        lifecycleOwner: LifecycleOwner,
        previewView: PreviewView,
        useFrontCamera: Boolean,
        cameraMode: CameraMode,
        flashMode: FlashMode,
        settingsState: CameraSettingsState,
        onCapabilitiesReady: (SensorCapabilities?) -> Unit = {},
        onHardwareFeedback: (CameraHardwareFeedback) -> Unit = {},
        onAnalysisFrame: (DetectedSubjectFrame) -> Unit,
        onZoomRangeReady: (minZoom: Float, maxZoom: Float) -> Unit
    ) {
        val thisBindGen = ++bindGeneration
        previewViewRef = previewView
        isFrontCamera = useFrontCamera
        currentFlashMode = flashMode
        hardwareFeedbackListener = onHardwareFeedback

        val sensorCaps = CameraCapabilities.inspect(context, useFrontCamera)
        currentSensorCaps = sensorCaps
        val clampedSettings = settingsState.clampedFor(sensorCaps)
        activeSettings = clampedSettings
        lastAppliedExposureMode = null
        lastAppliedEvNormalized = Float.NaN
        onCapabilitiesReady(sensorCaps)

        // Inicializa integração Magisk (otimizações de captura) uma única vez
        if (!magiskInitialized) {
            magiskJob = cameraScope.launch {
                magiskManager.initialize(cameraScope)
            }
            magiskInitialized = true
        }

        // Captura normal usa ImageCapture em resolução total + processamento computacional.
        zslEnabled = false

        val providerFuture = ProcessCameraProvider.getInstance(context)
        providerFuture.addListener({
            // Ignora callbacks atrasados de binds anteriores (previne sobrescrita de estado recente)
            if (thisBindGen != bindGeneration) return@addListener

            val provider = providerFuture.get()
            cameraProvider = provider

            val baseSelector = if (useFrontCamera) {
                CameraSelector.DEFAULT_FRONT_CAMERA
            } else {
                CameraSelector.DEFAULT_BACK_CAMERA
            }

            // Não usar extensões de fabricante quando em modo manual ou balanço/foco travado,
            // pois extensões costumam sobrescrever AE_MODE_OFF e voltar para exposição automática.
            val useBaseSelector = clampedSettings.isManualExposure ||
                clampedSettings.whiteBalanceMode == WhiteBalanceControlMode.LOCKED ||
                clampedSettings.focusMode == FocusControlMode.MANUAL_LOCK
            val selector = if (useBaseSelector) {
                baseSelector
            } else {
                runCatching {
                    val extManager = ExtensionsManager.getInstanceAsync(context, provider).get()
                    if (cameraMode == CameraMode.PHOTO &&
                        extManager.isExtensionAvailable(baseSelector, ExtensionMode.AUTO)
                    ) {
                        extManager.getExtensionEnabledCameraSelector(baseSelector, ExtensionMode.AUTO)
                    } else {
                        baseSelector
                    }
                }.getOrDefault(baseSelector)
            }

            if (thisBindGen != bindGeneration) return@addListener

            val highFpsRange = if (clampedSettings.isManualExposure) null else findBestHighFpsRange(useFrontCamera)
            val callbackRef = createSessionFeedbackCallback(thisBindGen)

            val previewBuilder = Preview.Builder()
            val previewExtender = Camera2Interop.Extender(previewBuilder)
            if (highFpsRange != null) {
                previewExtender.setCaptureRequestOption(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, highFpsRange)
            }
            previewExtender.setSessionCaptureCallback(callbackRef)
            applyCamera2Options(previewExtender, sensorCaps, activeSettings)
            val preview = previewBuilder
                .build()
                .also { it.setSurfaceProvider(previewView.surfaceProvider) }

            val analysisSelector = ResolutionSelector.Builder()
                .setResolutionStrategy(
                    ResolutionStrategy(
                        Size(640, 480),
                        ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER
                    )
                )
                .build()

            val analysisBuilder = ImageAnalysis.Builder()
                .setResolutionSelector(analysisSelector)
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            if (highFpsRange != null) {
                Camera2Interop.Extender(analysisBuilder)
                    .setCaptureRequestOption(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, highFpsRange)
            }
            val analysis = analysisBuilder.build()
            analysis.setAnalyzer(cameraExecutor) { imageProxy ->
                if (zslEnabled) {
                    val now = System.currentTimeMillis()
                    if (now - lastZslFrameTimeMs >= 250L) {
                        lastZslFrameTimeMs = now
                        runCatching { zslBuffer.addFrame(imageProxy) }
                    }
                }
                analyzeProxy(imageProxy, useFrontCamera, onAnalysisFrame)
            }

            val effectiveFlash = if (activeSettings.isManualExposure) FlashMode.OFF else flashMode

            try {
                provider.unbindAll()

                val boundCamera = if (cameraMode == CameraMode.VIDEO) {
                    val recorder = Recorder.Builder()
                        .setQualitySelector(QualitySelector.from(Quality.HIGHEST))
                        .build()
                    val vCapture = VideoCapture.withOutput(recorder)
                    videoCapture = vCapture
                    imageCapture = null

                    provider.bindToLifecycle(
                        lifecycleOwner,
                        baseSelector,
                        preview,
                        vCapture,
                        analysis
                    )
                } else {
                    val captureMode = if (activeSettings.isManualExposure) {
                        // Evita hooks multi-frame/ZSL do HAL3 que ignoram AE_MODE_OFF em modo manual
                        ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY
                    } else {
                        ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY
                    }
                    val captureBuilder = ImageCapture.Builder()
                        .setCaptureMode(captureMode)
                        .setJpegQuality(98)
                        .setFlashMode(mapFlashMode(effectiveFlash))

                    val captureExtender = Camera2Interop.Extender(captureBuilder)
                    applyCamera2Options(captureExtender, sensorCaps, activeSettings)

                    val capture = captureBuilder.build()
                    imageCapture = capture
                    videoCapture = null

                    provider.bindToLifecycle(
                        lifecycleOwner,
                        selector,
                        preview,
                        capture,
                        analysis
                    )
                }

                camera = boundCamera
                // Garante sincronia imediata no Camera2CameraControl (evita sobrescrita inicial da sessão)
                applySettingsLive(activeSettings)
                val zoomState = boundCamera.cameraInfo.zoomState.value
                onZoomRangeReady(
                    zoomState?.minZoomRatio ?: 1f,
                    zoomState?.maxZoomRatio ?: 8f
                )
            } catch (_: Exception) {
                // Fallback seguro mantendo todas as opções Camera2 manuais na captura final
                runCatching {
                    provider.unbindAll()
                    val fallbackBuilder = ImageCapture.Builder()
                        .setCaptureMode(
                            if (activeSettings.isManualExposure) {
                                ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY
                            } else {
                                ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY
                            }
                        )
                        .setJpegQuality(98)
                        .setFlashMode(mapFlashMode(effectiveFlash))
                    val fallbackExtender = Camera2Interop.Extender(fallbackBuilder)
                    applyCamera2Options(fallbackExtender, sensorCaps, activeSettings)
                    val fallbackCapture = fallbackBuilder.build()
                    imageCapture = fallbackCapture
                    val bound = provider.bindToLifecycle(
                        lifecycleOwner,
                        baseSelector,
                        preview,
                        fallbackCapture,
                        analysis
                    )
                    camera = bound
                    applySettingsLive(activeSettings)
                }
            }
        }, ContextCompat.getMainExecutor(context))
    }

    /**
     * Atualiza parâmetros manuais/automáticos AO VIVO via Camera2CameraControl
     * (fonte autoritativa única para visor e captura final).
     * Não chama enableTorch nem mexe em flashMode a cada movimento do slider
     * para evitar resets do HAL3.
     */
    @OptIn(ExperimentalCamera2Interop::class)
    fun applySettingsLive(settingsState: CameraSettingsState) {
        val caps = currentSensorCaps
        val clamped = settingsState.clampedFor(caps)
        if (clamped.stateVersion < activeSettings.stateVersion) return
        val modeChanged = lastAppliedExposureMode != clamped.exposureMode
        val evChanged = kotlin.math.abs(clamped.requestedExposureCompNormalized - lastAppliedEvNormalized) > 0.005f
        activeSettings = clamped

        val cam = camera ?: return
        val optionsBuilder = CaptureRequestOptions.Builder()

        if (clamped.isManualExposure && caps?.isoRange != null && caps.exposureTimeRangeNs != null) {
            val shutterNs = clamped.requestedShutterNsFor(caps)
            val minFrameDurationNs = maxOf(shutterNs, 33_333_333L)
            optionsBuilder
                .setCaptureRequestOption(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                .setCaptureRequestOption(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
                .setCaptureRequestOption(CaptureRequest.CONTROL_AE_LOCK, false)
                .setCaptureRequestOption(CaptureRequest.SENSOR_SENSITIVITY, clamped.requestedIso)
                .setCaptureRequestOption(CaptureRequest.SENSOR_EXPOSURE_TIME, shutterNs)
                .setCaptureRequestOption(CaptureRequest.SENSOR_FRAME_DURATION, minFrameDurationNs)

            // Só desliga flash/tocha na transição para MANUAL (nunca a cada tick do slider!)
            if (modeChanged) {
                imageCapture?.flashMode = ImageCapture.FLASH_MODE_OFF
                if (cam.cameraInfo.hasFlashUnit()) {
                    runCatching { cam.cameraControl.enableTorch(false) }
                }
                // Zera EV no CameraX uma única vez para não conflitar com AE_MODE_OFF
                runCatching { cam.cameraControl.setExposureCompensationIndex(0) }
            }
        } else {
            optionsBuilder
                .setCaptureRequestOption(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                .setCaptureRequestOption(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
            if (modeChanged) {
                imageCapture?.flashMode = mapFlashMode(currentFlashMode)
            }
            if (modeChanged || evChanged) {
                applyExposureCompIndexInternal(cam, clamped.requestedExposureCompNormalized)
            }
        }

        lastAppliedExposureMode = clamped.exposureMode
        lastAppliedEvNormalized = clamped.requestedExposureCompNormalized

        if (caps?.supportsAwbLock == true) {
            optionsBuilder.setCaptureRequestOption(
                CaptureRequest.CONTROL_AWB_LOCK,
                clamped.whiteBalanceMode == WhiteBalanceControlMode.LOCKED
            )
        }

        if (clamped.focusMode == FocusControlMode.MANUAL_LOCK && caps?.supportsManualFocus == true) {
            optionsBuilder.setCaptureRequestOption(
                CaptureRequest.CONTROL_AF_MODE,
                CaptureRequest.CONTROL_AF_MODE_OFF
            )
        } else {
            optionsBuilder.setCaptureRequestOption(
                CaptureRequest.CONTROL_AF_MODE,
                CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE
            )
        }

        runCatching {
            Camera2CameraControl.from(cam.cameraControl).setCaptureRequestOptions(optionsBuilder.build())
        }
    }

    private fun createSessionFeedbackCallback(boundGen: Long): CameraCaptureSession.CaptureCallback {
        return object : CameraCaptureSession.CaptureCallback() {
            override fun onCaptureCompleted(
                session: CameraCaptureSession,
                request: CaptureRequest,
                result: TotalCaptureResult
            ) {
                if (boundGen != bindGeneration) return
                val now = System.currentTimeMillis()
                // Atualiza telemetria em ~4 Hz para não sobrecarregar Compose
                if (now - lastFeedbackSentMs < 240L) return
                lastFeedbackSentMs = now

                val snapshot = activeSettings
                val aeMode = result.get(CaptureResult.CONTROL_AE_MODE)
                val iso = result.get(CaptureResult.SENSOR_SENSITIVITY)
                val shutterNs = result.get(CaptureResult.SENSOR_EXPOSURE_TIME)
                val awbLocked = result.get(CaptureResult.CONTROL_AWB_LOCK)
                val afMode = result.get(CaptureResult.CONTROL_AF_MODE)
                val isManualSensor = aeMode == CaptureResult.CONTROL_AE_MODE_OFF

                val warning = when {
                    snapshot.isManualExposure && aeMode != null && aeMode != CaptureResult.CONTROL_AE_MODE_OFF ->
                        "O hardware desta câmera manteve exposição automática (AE_MODE_OFF ignorado pelo HAL)."
                    snapshot.isManualExposure && iso != null && kotlin.math.abs(iso - snapshot.requestedIso) > (snapshot.requestedIso * 0.12f).coerceAtLeast(15f) ->
                        "ISO solicitado (${snapshot.requestedIso}) difere do aceito pelo sensor ($iso)."
                    snapshot.isManualExposure && shutterNs != null -> {
                        val reqNs = snapshot.requestedShutterNsFor(currentSensorCaps)
                        val relDiff = kotlin.math.abs(shutterNs - reqNs).toFloat() / reqNs.coerceAtLeast(1L).toFloat()
                        if (relDiff > 0.15f) {
                            "Obturador aceito (${String.format(java.util.Locale.US, "%.1f ms", shutterNs / 1_000_000f)}) difere do solicitado."
                        } else null
                    }
                    else -> null
                }

                val feedback = CameraHardwareFeedback(
                    stateVersion = snapshot.stateVersion,
                    acceptedAeMode = aeMode,
                    acceptedIso = iso,
                    acceptedShutterNs = shutterNs,
                    acceptedAwbLocked = awbLocked,
                    acceptedAfMode = afMode,
                    isManualActiveOnSensor = isManualSensor,
                    mismatchWarning = warning
                )
                ContextCompat.getMainExecutor(context).execute {
                    // Verifica novamente versão e geração na Main thread antes de notificar a UI
                    if (boundGen == bindGeneration && feedback.stateVersion == activeSettings.stateVersion) {
                        hardwareFeedbackListener?.invoke(feedback)
                    }
                }
            }
        }
    }


    @OptIn(ExperimentalCamera2Interop::class)
    private fun <T> applyCamera2Options(
        extender: Camera2Interop.Extender<T>,
        sensorCaps: SensorCapabilities?,
        settings: CameraSettingsState
    ) {
        if (settings.focusMode == FocusControlMode.MANUAL_LOCK && sensorCaps?.supportsManualFocus == true) {
            extender.setCaptureRequestOption(
                CaptureRequest.CONTROL_AF_MODE,
                CaptureRequest.CONTROL_AF_MODE_OFF
            )
        } else {
            extender.setCaptureRequestOption(
                CaptureRequest.CONTROL_AF_MODE,
                CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE
            )
        }
        if (sensorCaps?.supportsHighQualityNoiseReduction == true) {
            extender.setCaptureRequestOption(
                CaptureRequest.NOISE_REDUCTION_MODE,
                CaptureRequest.NOISE_REDUCTION_MODE_HIGH_QUALITY
            )
        }
        if (sensorCaps?.supportsHighQualityEdge == true) {
            extender.setCaptureRequestOption(
                CaptureRequest.EDGE_MODE,
                CaptureRequest.EDGE_MODE_HIGH_QUALITY
            )
        }
        if (sensorCaps?.supportsOis == true) {
            extender.setCaptureRequestOption(
                CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
                CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON
            )
        }
        if (sensorCaps?.supportsAwbLock == true) {
            extender.setCaptureRequestOption(
                CaptureRequest.CONTROL_AWB_LOCK,
                settings.whiteBalanceMode == WhiteBalanceControlMode.LOCKED
            )
        }
        if (settings.isManualExposure && sensorCaps?.isoRange != null && sensorCaps.exposureTimeRangeNs != null) {
            // Apenas trava AE_MODE_OFF na criação da sessão. Os valores dinâmicos de ISO,
            // obturador e frame duration são mantidos exclusivamente via Camera2CameraControl
            // para evitar conflito com valores antigos gravados no builder.
            extender.setCaptureRequestOption(
                CaptureRequest.CONTROL_MODE,
                CaptureRequest.CONTROL_MODE_AUTO
            )
            extender.setCaptureRequestOption(
                CaptureRequest.CONTROL_AE_MODE,
                CaptureRequest.CONTROL_AE_MODE_OFF
            )
        }
    }

    private fun findBestHighFpsRange(useFront: Boolean): Range<Int>? {
        return runCatching {
            val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val targetFacing = if (useFront) {
                CameraCharacteristics.LENS_FACING_FRONT
            } else {
                CameraCharacteristics.LENS_FACING_BACK
            }
            val camId = manager.cameraIdList.firstOrNull { id ->
                manager.getCameraCharacteristics(id)
                    .get(CameraCharacteristics.LENS_FACING) == targetFacing
            } ?: return null

            val ranges = manager.getCameraCharacteristics(camId)
                .get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
                ?: return null

            ranges
                .filter { it.upper <= 120 }
                .maxWithOrNull(compareBy<Range<Int>> { it.upper }.thenBy { it.lower })
        }.getOrNull()
    }

    @OptIn(ExperimentalGetImage::class)
    private fun analyzeProxy(
        imageProxy: androidx.camera.core.ImageProxy,
        mirrorX: Boolean,
        onResult: (DetectedSubjectFrame) -> Unit
    ) {
        val mediaImage = imageProxy.image
        if (mediaImage == null || isProcessingAnalysis) {
            imageProxy.close()
            return
        }

        isProcessingAnalysis = true
        val metrics = computeSceneMetrics(imageProxy)
        val rotation = imageProxy.imageInfo.rotationDegrees
        val inputImage = InputImage.fromMediaImage(mediaImage, rotation)

        val rotatedWidth = if (rotation == 90 || rotation == 270) {
            imageProxy.height.toFloat()
        } else {
            imageProxy.width.toFloat()
        }
        val rotatedHeight = if (rotation == 90 || rotation == 270) {
            imageProxy.width.toFloat()
        } else {
            imageProxy.height.toFloat()
        }

        objectDetector.process(inputImage)
            .addOnSuccessListener { objects ->
                val primary = selectPrimaryObject(objects)
                if (primary != null && rotatedWidth > 0f && rotatedHeight > 0f) {
                    val rect = primary.boundingBox
                    var left = rect.left / rotatedWidth
                    var right = rect.right / rotatedWidth
                    if (mirrorX) {
                        val mirroredLeft = 1f - right
                        val mirroredRight = 1f - left
                        left = mirroredLeft
                        right = mirroredRight
                    }
                    val normalized = NormalizedRect(
                        left = left,
                        top = rect.top / rotatedHeight,
                        right = right,
                        bottom = rect.bottom / rotatedHeight
                    ).clamped()

                    val label = translateCategory(primary.labels.firstOrNull()?.text)
                    onResult(
                        DetectedSubjectFrame(
                            box = normalized,
                            label = label,
                            trackingId = primary.trackingId,
                            sceneMetrics = metrics
                        )
                    )
                } else {
                    onResult(
                        DetectedSubjectFrame(
                            box = null,
                            label = "Assunto",
                            trackingId = null,
                            sceneMetrics = metrics
                        )
                    )
                }
            }
            .addOnFailureListener {
                onResult(
                    DetectedSubjectFrame(
                        box = null,
                        label = "Assunto",
                        trackingId = null,
                        sceneMetrics = metrics
                    )
                )
            }
            .addOnCompleteListener {
                isProcessingAnalysis = false
                imageProxy.close()
            }
    }

    private fun selectPrimaryObject(objects: List<DetectedObject>): DetectedObject? {
        if (objects.isEmpty()) return null
        return objects.maxByOrNull { obj ->
            val r = obj.boundingBox
            r.width().toLong() * r.height().toLong()
        }
    }

    private fun translateCategory(raw: String?): String {
        return when (raw?.lowercase()) {
            "fashion good" -> "Vestuário"
            "food" -> "Alimento"
            "home good" -> "Objeto"
            "place" -> "Paisagem / Local"
            "plant" -> "Natureza / Planta"
            else -> "Assunto"
        }
    }

    private fun computeSceneMetrics(
        imageProxy: androidx.camera.core.ImageProxy
    ): LocalCompositionAnalyzer.SceneMetrics {
        val yPlane = imageProxy.planes.getOrNull(0)
            ?: return LocalCompositionAnalyzer.SceneMetrics(128f, 128f, 128f, 0f, 0f)
        val uPlane = imageProxy.planes.getOrNull(1)
        val vPlane = imageProxy.planes.getOrNull(2)

        val yBuf = yPlane.buffer.apply { rewind() }
        val ySize = yBuf.remaining()
        if (ySize == 0) return LocalCompositionAnalyzer.SceneMetrics(128f, 128f, 128f, 0f, 0f)

        val thirdBoundary = ySize / 3
        val bottomBoundary = (ySize * 2) / 3
        var sumAll = 0L
        var countAll = 0
        var sumTop = 0L
        var countTop = 0
        var sumBottom = 0L
        var countBottom = 0

        val step = 24
        var idx = 0
        while (idx < ySize) {
            val luma = yBuf.get(idx).toInt() and 0xFF
            sumAll += luma
            countAll++
            if (idx < thirdBoundary) {
                sumTop += luma
                countTop++
            } else if (idx > bottomBoundary) {
                sumBottom += luma
                countBottom++
            }
            idx += step
        }

        var greenHits = 0
        var skyHits = 0
        var chromaSamples = 0
        if (uPlane != null && vPlane != null) {
            val uBuf = uPlane.buffer.apply { rewind() }
            val vBuf = vPlane.buffer.apply { rewind() }
            val uvSize = minOf(uBuf.remaining(), vBuf.remaining())
            val uvTop = uvSize / 3
            var uvIdx = 0
            while (uvIdx < uvSize) {
                val u = uBuf.get(uvIdx).toInt() and 0xFF
                val v = vBuf.get(uvIdx).toInt() and 0xFF
                chromaSamples++
                if (u < 120 && v < 120) greenHits++
                if (uvIdx < uvTop && u > 134 && v < 122) skyHits++
                uvIdx += 12
            }
        }

        val avgLuma = if (countAll > 0) sumAll.toFloat() / countAll else 128f
        val topLuma = if (countTop > 0) sumTop.toFloat() / countTop else avgLuma
        val bottomLuma = if (countBottom > 0) sumBottom.toFloat() / countBottom else avgLuma
        val greenRatio = if (chromaSamples > 0) greenHits.toFloat() / chromaSamples else 0f
        val skyRatio = if (chromaSamples > 0) skyHits.toFloat() / (chromaSamples / 3f).coerceAtLeast(1f) else 0f

        return LocalCompositionAnalyzer.SceneMetrics(
            averageLuma = avgLuma,
            topLuma = topLuma,
            bottomLuma = bottomLuma,
            greenRatio = greenRatio,
            blueSkyRatio = skyRatio
        )
    }

    fun setZoomRatio(requestedZoom: Float) {
        val cam = camera ?: return
        val state = cam.cameraInfo.zoomState.value
        val minZ = state?.minZoomRatio ?: 1f
        val maxZ = state?.maxZoomRatio ?: 8f
        cam.cameraControl.setZoomRatio(requestedZoom.coerceIn(minZ, maxZ))
    }

    fun setExposureCompensationNormalized(normalized: Float) {
        // Ignora EV quando exposição manual (ISO + Obturador) está ativa para não reativar AE
        if (activeSettings.isManualExposure) return
        val clampedEv = normalized.coerceIn(-1f, 1f)
        activeSettings = activeSettings.withBump {
            copy(requestedExposureCompNormalized = clampedEv)
        }
        val cam = camera ?: return
        applyExposureCompIndexInternal(cam, clampedEv)
    }

    private fun applyExposureCompIndexInternal(cam: Camera, normalized: Float) {
        val expState = cam.cameraInfo.exposureState
        if (!expState.isExposureCompensationSupported) return
        val range = expState.exposureCompensationRange
        val idx = if (normalized >= 0f) {
            (normalized * range.upper).roundToInt()
        } else {
            (-normalized * range.lower).roundToInt()
        }.coerceIn(range.lower, range.upper)
        cam.cameraControl.setExposureCompensationIndex(idx)
    }

    fun setFlashMode(flashMode: FlashMode) {
        currentFlashMode = flashMode
        // Em modo manual, não ativa flash/tocha pois o HAL pode forçar AE_MODE_ON
        if (activeSettings.isManualExposure) {
            imageCapture?.flashMode = ImageCapture.FLASH_MODE_OFF
            return
        }
        imageCapture?.flashMode = mapFlashMode(flashMode)
        val cam = camera ?: return
        if (cam.cameraInfo.hasFlashUnit()) {
            val enableTorch = flashMode == FlashMode.ON && !isFrontCamera
            runCatching { cam.cameraControl.enableTorch(enableTorch) }
        }
    }

    fun setTorchEnabled(enabled: Boolean) {
        if (activeSettings.isManualExposure) return
        val cam = camera ?: return
        if (cam.cameraInfo.hasFlashUnit()) {
            runCatching { cam.cameraControl.enableTorch(enabled && !isFrontCamera) }
        }
    }

    fun focusAt(normalizedX: Float, normalizedY: Float, lockAeAf: Boolean = false) {
        val cam = camera ?: return
        val view = previewViewRef ?: return
        if (view.width <= 0 || view.height <= 0) return

        val point = view.meteringPointFactory.createPoint(
            normalizedX * view.width,
            normalizedY * view.height
        )
        // Correção crítica: em modo manual, NUNCA incluir FLAG_AE no toque para foco!
        // Anteriormente, o auto-cancel de 3s resetava o ISO e o obturador manual.
        val flags = if (activeSettings.isManualExposure) {
            FocusMeteringAction.FLAG_AF
        } else {
            FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE
        }
        val builder = FocusMeteringAction.Builder(point, flags)
        if (lockAeAf || activeSettings.focusMode == FocusControlMode.MANUAL_LOCK) {
            builder.disableAutoCancel()
        } else {
            builder.setAutoCancelDuration(3, TimeUnit.SECONDS)
        }
        runCatching { cam.cameraControl.startFocusAndMetering(builder.build()) }
    }

    fun unlockFocusAndMetering() {
        runCatching { camera?.cameraControl?.cancelFocusAndMetering() }
        // Reaplica imediatamente o estado manual caso o cancel tenha interferido no HAL
        if (activeSettings.isManualExposure) {
            applySettingsLive(activeSettings)
        }
    }

    fun capturePreviewBitmap(): Bitmap? {
        return previewViewRef?.bitmap
    }

    /**
     * Captura rápida com Congelamento de Movimento real (obturador rápido + ISO adaptado à cena)
     * e suporte automático a rajada de 6 quadros em zoom alto (>= 2.0x).
     */
    @OptIn(ExperimentalCamera2Interop::class)

    private fun estimateFreezeIso(
        sceneMeanLuma: Float,
        shutterMs: Float,
        sensorCaps: SensorCapabilities?
    ): Int {
        // Quanto menor o tempo de obturador (1 ms vs 4 ms) e mais escura a cena, maior o ISO necessário
        val baseIso = when {
            sceneMeanLuma >= 165f -> 100f   // Sol forte
            sceneMeanLuma >= 125f -> 260f   // Dia nublado / boa luz
            sceneMeanLuma >= 85f -> 650f    // Ambiente interno iluminado
            else -> 1300f                   // Pouca luz
        }
        val shutterFactor = (4.0f / shutterMs.coerceAtLeast(0.5f)).coerceIn(1.0f, 3.0f)
        val rawIso = (baseIso * shutterFactor).roundToInt()
        val range = sensorCaps?.isoRange
        return if (range != null) rawIso.coerceIn(range.lower, range.upper) else rawIso.coerceIn(100, 3200)
    }

    /**
     * Captura rajada multi-quadro apenas quando um recurso avançado (MF-SR ou Burst Fusion)
     * está explicitamente ativado. Com todos desativados, nenhuma captura extra é realizada.
     */
    suspend fun captureAdvancedBurstFiles(
        frameCount: Int,
        
        onFrameCaptured: (captured: Int, total: Int) -> Unit
    ): List<File> {
        val capture = imageCapture ?: return emptyList()
        val cam = camera
        val total = frameCount.coerceIn(2, 8)
        val capturedFiles = mutableListOf<File>()
        val cacheDir = File(context.cacheDir, "burst_frames").apply { mkdirs() }

        val expState = cam?.cameraInfo?.exposureState
        val canBracket = false
        val evOffsets = if (canBracket) {
            val range = expState!!.exposureCompensationRange
            val hi = range.upper.coerceAtMost(5)
            val lo = range.lower.coerceAtLeast(-5)
            List(total) { i ->
                val t = if (total == 1) 0f else (i.toFloat() / (total - 1)) * 2f - 1f
                if (t >= 0f) (t * hi).roundToInt().coerceIn(range.lower, range.upper)
                else (-t * lo).roundToInt().coerceIn(range.lower, range.upper)
            }
        } else {
            List(total) { 0 }
        }

        try {
            for (i in 0 until total) {
                val ev = evOffsets[i]
                if (canBracket && cam != null) {
                    cam.cameraControl.setExposureCompensationIndex(ev)
                    delay(45L)
                }
                val outFile = File(cacheDir, "adv_${System.currentTimeMillis()}_$i.jpg")
                if (takeSinglePicture(capture, outFile)) {
                    capturedFiles.add(outFile)
                    onFrameCaptured(capturedFiles.size, total)
                }
            }
        } finally {
            if (canBracket && cam != null) {
                cam.cameraControl.setExposureCompensationIndex(0)
            }
        }
        return capturedFiles
    }

    suspend fun captureSingleHighResFile(): File? {
        val capture = imageCapture ?: return null
        val cacheDir = File(context.cacheDir, "burst_frames").apply { mkdirs() }
        val outFile = File(cacheDir, "single_${System.currentTimeMillis()}.jpg")
        val ok = takeSinglePicture(capture, outFile)
        return if (ok) outFile else null
    }

    /**
     * Captura com Zero Shutter Lag (ZSL).
     * Seleciona o frame mais próximo do instante do toque do buffer circular,
     * evitando o atraso de iniciar uma nova captura via ImageCapture.
     *
     * Se o ZSL não estiver disponível ou o buffer estiver vazio, faz fallback
     * para captura convencional via ImageCapture.
     */
    suspend fun captureWithZsl(touchTimestampMillis: Long): File? {
        val capture = imageCapture ?: return null

        return captureSingleHighResFile()
    }

    /**
     * Retorna se o ZSL está ativo e pronto para captura instantânea.
     */
    fun isZslActive(): Boolean = zslEnabled && zslBuffer.size > 0

    fun startVideoRecording(
        onVideoSaved: (Uri?) -> Unit,
        onError: (String) -> Unit
    ): Boolean {
        val vCapture = videoCapture ?: return false
        if (activeRecording != null) return false

        val filename = "LuminaCam_Video_${System.currentTimeMillis()}.mp4"
        val contentValues = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, filename)
            put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(
                    MediaStore.Video.Media.RELATIVE_PATH,
                    "${Environment.DIRECTORY_MOVIES}/LuminaCam"
                )
            }
        }

        val outputOptions = MediaStoreOutputOptions.Builder(
            context.contentResolver,
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        )
            .setContentValues(contentValues)
            .build()

        val hasAudio = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

        var pending = vCapture.output.prepareRecording(context, outputOptions)
        if (hasAudio) {
            pending = pending.withAudioEnabled()
        }

        activeRecording = pending.start(ContextCompat.getMainExecutor(context)) { event ->
            if (event is VideoRecordEvent.Finalize) {
                activeRecording = null
                if (event.hasError()) {
                    onError("Erro ao gravar vídeo (${event.error})")
                } else {
                    onVideoSaved(event.outputResults.outputUri)
                }
            }
        }
        return true
    }

    fun stopVideoRecording() {
        activeRecording?.stop()
        activeRecording = null
    }

    private suspend fun takeSinglePicture(
        capture: ImageCapture,
        outputFile: File
    ): Boolean = suspendCancellableCoroutine { cont ->
        val options = ImageCapture.OutputFileOptions.Builder(outputFile).build()
        capture.takePicture(
            options,
            cameraExecutor,
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                    if (cont.isActive) cont.resume(true)
                }

                override fun onError(exception: ImageCaptureException) {
                    if (cont.isActive) cont.resume(false)
                }
            }
        )
    }

    private fun mapFlashMode(mode: FlashMode): Int = when (mode) {
        FlashMode.OFF -> ImageCapture.FLASH_MODE_OFF
        FlashMode.AUTO -> ImageCapture.FLASH_MODE_AUTO
        FlashMode.ON -> ImageCapture.FLASH_MODE_ON
    }

    fun unbindForRawCapture() {
        bindGeneration++
        camera = null
        imageCapture = null
        videoCapture = null
        runCatching { cameraProvider?.unbindAll() }
    }

    /**
     * Libera a sessão CameraX na thread principal, invalida callbacks antigos e aguarda
     * o HAL3 devolver o dispositivo antes de abrir a sessão Camera2 RAW_SENSOR.
     */
    suspend fun unbindAndWaitForRelease(settleDelayMs: Long = 220L) {
        withContext(Dispatchers.Main) {
            bindGeneration++
            camera = null
            imageCapture = null
            videoCapture = null
            runCatching { cameraProvider?.unbindAll() }
        }
        delay(settleDelayMs.coerceAtLeast(100L))
    }

    /**
     * Captura Inteligente Anti-Borrão (opcional):
     * tira 3 fotos rápidas seguidas, mede a nitidez de cada uma em baixa resolução
     * (baixo uso de RAM) e retorna apenas a mais nítida, apagando as demais.
     */
    suspend fun captureSmartSharpestFile(
        frameCount: Int = 3,
        onFrameCaptured: (Int, Int) -> Unit = { _, _ -> }
    ): File? {
        val capture = imageCapture ?: return null
        val total = frameCount.coerceIn(2, 5)
        val cacheDir = File(context.cacheDir, "smart_burst").apply { mkdirs() }
        val captured = mutableListOf<File>()

        for (i in 0 until total) {
            val outFile = File(cacheDir, "sb_${System.currentTimeMillis()}_$i.jpg")
            val ok = takeSinglePicture(capture, outFile)
            if (ok && outFile.exists() && outFile.length() > 0L) {
                captured.add(outFile)
                onFrameCaptured(captured.size, total)
            } else {
                outFile.delete()
            }
            if (i < total - 1) delay(35L)
        }

        if (captured.isEmpty()) return null
        if (captured.size == 1) return captured.first()

        var bestFile = captured.first()
        var bestScore = -1.0
        for (file in captured) {
            val score = measureFileSharpness(file)
            if (score > bestScore) {
                bestScore = score
                bestFile = file
            }
        }
        captured.filter { it != bestFile }.forEach { runCatching { it.delete() } }
        return bestFile
    }

    private fun measureFileSharpness(file: File): Double {
        return try {
            val opts = android.graphics.BitmapFactory.Options().apply {
                inSampleSize = 8
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            val bmp = android.graphics.BitmapFactory.decodeFile(file.absolutePath, opts) ?: return 0.0
            val w = bmp.width
            val h = bmp.height
            if (w < 4 || h < 4) {
                bmp.recycle()
                return 0.0
            }
            val pixels = IntArray(w * h)
            bmp.getPixels(pixels, 0, w, 0, 0, w, h)
            bmp.recycle()

            var sumDiff = 0.0
            var count = 0
            for (y in 1 until h - 1 step 2) {
                val row = y * w
                for (x in 1 until w - 1 step 2) {
                    val p = pixels[row + x]
                    val pR = pixels[row + x + 1]
                    val pD = pixels[row + w + x]
                    val lum = ((p shr 16) and 0xFF) * 0.299 + ((p shr 8) and 0xFF) * 0.587 + (p and 0xFF) * 0.114
                    val lumR = ((pR shr 16) and 0xFF) * 0.299 + ((pR shr 8) and 0xFF) * 0.587 + (pR and 0xFF) * 0.114
                    val lumD = ((pD shr 16) and 0xFF) * 0.299 + ((pD shr 8) and 0xFF) * 0.587 + (pD and 0xFF) * 0.114
                    val gx = lum - lumR
                    val gy = lum - lumD
                    sumDiff += (gx * gx + gy * gy)
                    count++
                }
            }
            if (count == 0) 0.0 else sumDiff / count
        } catch (_: Throwable) {
            0.0
        }
    }

    fun release() {
        runCatching { camera?.cameraControl?.enableTorch(false) }
        runCatching { activeRecording?.stop() }
        runCatching { cameraProvider?.unbindAll() }
        runCatching { objectDetector.close() }
        runCatching { cameraExecutor.shutdown() }
        zslBuffer.clear()
        magiskJob?.cancel()
    }
}
