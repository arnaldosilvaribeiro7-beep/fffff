package com.luminacam.app.camera

import android.Manifest
import android.annotation.SuppressLint
import android.app.ActivityManager
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.BlackLevelPattern
import android.hardware.camera2.params.ColorSpaceTransform
import android.hardware.camera2.params.LensShadingMap
import android.hardware.camera2.params.RggbChannelVector
import android.location.LocationManager
import android.media.Image
import android.media.ImageReader
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import androidx.core.content.ContextCompat
import com.luminacam.app.processing.OpenCvComputationalEngine
import com.luminacam.app.processing.PhotographicSignalProcessor
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.imgproc.Imgproc
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

data class RawSupportInfo(
    val cameraId: String?,
    val isSupported: Boolean,
    val width: Int = 0,
    val height: Int = 0,
    val cfaPattern: Int = CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_RGGB,
    val statusLabel: String,
    val hasRawCapabilityFlag: Boolean = false,
    val hasPhysicalSubCamera: Boolean = false,
    val rawFormatName: String = "RAW_SENSOR",
    val discoveredRawIds: List<String> = emptyList()
)

data class SmartRawExifMeta(
    val make: String = Build.MANUFACTURER,
    val model: String = Build.MODEL,
    val iso: Int? = null,
    val exposureTimeNs: Long? = null,
    val aperture: Float? = null,
    val focalLengthMm: Float? = null,
    val exposureModeLabel: String = "AUTO",
    val dateTimeOriginal: String? = null,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val altitude: Double? = null
)

data class SmartRawCaptureResult(
    val bitmap: Bitmap,
    val framesCaptured: Int,
    val framesFused: Int,
    val usedTrueRawSensor: Boolean,
    val usedFullResBayer: Boolean,
    val usedLensShadingMap: Boolean,
    val usedColorMatrix: Boolean,
    val exifMeta: SmartRawExifMeta,
    val pathNote: String
)

sealed class RawCaptureOutcome {
    data class Success(val result: SmartRawCaptureResult) : RawCaptureOutcome()
    data class Unavailable(val reason: String) : RawCaptureOutcome()
    data class SessionError(val reason: String) : RawCaptureOutcome()
}

private data class RawCandidate(
    val cameraId: String,
    val width: Int,
    val height: Int,
    val cfaPattern: Int,
    val hasRawCapability: Boolean,
    val isPhysicalSub: Boolean,
    val isLogicalWrapper: Boolean,
    val score: Long
)

/**
 * Motor corrigido de Captura Inteligente RAW Multi-Quadro (Camera2 RAW_SENSOR + ImageReader):
 *
 * Correções estruturais:
 * - Descobre TODAS as câmeras e sub-câmeras físicas compatíveis com RAW_SENSOR
 *   (nunca assume apenas manager.cameraIdList.firstOrNull()).
 * - Retenta abertura da câmera em caso de CAMERA_IN_USE após unbind do CameraX.
 * - Associa cada Image RAW ao seu TotalCaptureResult exato via SENSOR_TIMESTAMP (com fallback FIFO).
 * - Checa modos AF/AE suportados pelo sensor antes de aplicar chaves no CaptureRequest.
 * - Separa claramente Unavailable (hardware sem RAW) de SessionError (erro de sessão/timeout).
 * - Pipeline linear RAW correto:
 *   1. Subtração de black level por canal + normalização exata por (whiteLevel - blackLevel).
 *   2. Correção de pixels quentes/mortos no domínio Bayer ANTES do demosaicing.
 *   3. Aplicação real do mapa de sombreamento da lente (STATISTICS_LENS_SHADING_CORRECTION_MAP).
 *   4. Alinhamento par (preserva fase Bayer R/Gr/Gb/B) e fusão HDR+ com anti-ghosting.
 *   5. Demosaicing edge-aware em 16 bits (fallback seguro para demosaicing padrão).
 *   6. Balanço de branco linear (COLOR_CORRECTION_GAINS) + Matriz CCM 3×3 (COLOR_CORRECTION_TRANSFORM).
 *   7. Supressão de ruído cromático/moiré de demosaicing + roll-off fílmico + sRGB.
 *   8. Zero arquivos intermediários na galeria e fechamento imediato de todos os Image/buffers.
 */
object SmartRawCaptureEngine {

    private const val MAX_FULL_BAYER_PIXELS = 16_000_000L
    private const val MIN_FREE_RAM_FOR_FULL_BAYER_MB = 520L
    private const val MIN_FREE_RAM_FOR_MULTI_FRAME_MB = 260L

    fun inspectRawSupport(context: Context, isFront: Boolean): RawSupportInfo {
        return runCatching {
            val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val targetFacing = if (isFront) {
                CameraCharacteristics.LENS_FACING_FRONT
            } else {
                CameraCharacteristics.LENS_FACING_BACK
            }

            val candidates = mutableListOf<RawCandidate>()
            val inspectedSummary = mutableListOf<String>()
            val checkedIds = HashSet<String>()

            fun probeCameraId(id: String, isPhysicalSub: Boolean) {
                if (!checkedIds.add(id)) return
                val chars = runCatching { manager.getCameraCharacteristics(id) }.getOrNull() ?: return
                val facing = chars.get(CameraCharacteristics.LENS_FACING)
                if (facing != targetFacing && !isPhysicalSub) return

                val caps = chars.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: IntArray(0)
                val hasRawCap = caps.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_RAW)
                val isLogical = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
                    caps.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA)
                val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                val rawSizes = map?.getOutputSizes(ImageFormat.RAW_SENSOR)
                val bestSize = rawSizes?.maxByOrNull { it.width.toLong() * it.height.toLong() }
                val cfa = chars.get(CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT)
                    ?: CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_RGGB

                if (bestSize != null && bestSize.width >= 640 && bestSize.height >= 480) {
                    val pixels = bestSize.width.toLong() * bestSize.height.toLong()
                    // Prioriza: ID direto com capability RAW > sub-câmera física RAW > ID vendor com RAW_SENSOR
                    var score = pixels
                    if (hasRawCap) score += 1_000_000_000L
                    if (!isPhysicalSub) score += 100_000_000L
                    if (!isLogical) score += 50_000_000L
                    candidates.add(
                        RawCandidate(
                            cameraId = id,
                            width = bestSize.width,
                            height = bestSize.height,
                            cfaPattern = cfa,
                            hasRawCapability = hasRawCap,
                            isPhysicalSub = isPhysicalSub,
                            isLogicalWrapper = isLogical,
                            score = score
                        )
                    )
                } else {
                    val hw = when (chars.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL)) {
                        CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_3 -> "L3"
                        CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_FULL -> "FULL"
                        CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED -> "LTD"
                        CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LEGACY -> "LEG"
                        else -> "EXT"
                    }
                    val hasRaw10 = map?.getOutputSizes(ImageFormat.RAW10)?.isNotEmpty() == true
                    val rawTag = when {
                        hasRaw10 -> "RAW10"
                        hasRawCap -> "capRAW/sem size"
                        else -> "sem RAW_SENSOR"
                    }
                    inspectedSummary.add("ID $id ($hw: $rawTag)")
                }

                // Inspeciona sub-câmeras físicas de câmeras lógicas (Android 9+)
                if (isLogical && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    runCatching {
                        chars.physicalCameraIds.forEach { physId ->
                            probeCameraId(physId, isPhysicalSub = true)
                        }
                    }
                }
            }

            manager.cameraIdList.forEach { id -> probeCameraId(id, isPhysicalSub = false) }

            val best = candidates.maxByOrNull { it.score }
            if (best != null) {
                val allIds = candidates.sortedByDescending { it.score }.map { it.cameraId }
                val originTag = when {
                    best.isPhysicalSub -> "física"
                    best.hasRawCapability -> "nativo"
                    else -> "stream RAW"
                }
                RawSupportInfo(
                    cameraId = best.cameraId,
                    isSupported = true,
                    width = best.width,
                    height = best.height,
                    cfaPattern = best.cfaPattern,
                    hasRawCapabilityFlag = best.hasRawCapability,
                    hasPhysicalSubCamera = best.isPhysicalSub,
                    rawFormatName = "RAW_SENSOR",
                    discoveredRawIds = allIds,
                    statusLabel = "ID ${best.cameraId} ($originTag) • RAW_SENSOR ${best.width}×${best.height}"
                )
            } else {
                val detail = if (inspectedSummary.isEmpty()) {
                    "Nenhuma câmera encontrada para esta direção"
                } else {
                    "Sem RAW_SENSOR exposto (${inspectedSummary.joinToString(", ")})"
                }
                RawSupportInfo(
                    cameraId = null,
                    isSupported = false,
                    statusLabel = detail
                )
            }
        }.getOrElse { err ->
            RawSupportInfo(
                cameraId = null,
                isSupported = false,
                statusLabel = "Erro ao consultar Camera2: ${err.message ?: err.javaClass.simpleName}"
            )
        }
    }

    fun chooseAdaptiveFrameCount(
        context: Context,
        estimatedMeanLuma: Float,
        isManualExposure: Boolean
    ): Int {
        val freeMb = availableRamMb(context)
        if (freeMb < MIN_FREE_RAM_FOR_MULTI_FRAME_MB) return 2
        val base = when {
            estimatedMeanLuma < 55f -> 6
            estimatedMeanLuma < 95f -> 5
            estimatedMeanLuma < 145f -> 4
            else -> 3
        }
        val cappedByRam = when {
            freeMb < 450L -> 3
            freeMb < 720L -> 4
            else -> 6
        }
        val manualBias = if (isManualExposure) min(base, 4) else base
        return manualBias.coerceIn(2, cappedByRam)
    }

    private fun availableRamMb(context: Context): Long {
        return runCatching {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val info = ActivityManager.MemoryInfo()
            am.getMemoryInfo(info)
            info.availMem / (1024L * 1024L)
        }.getOrDefault(768L)
    }

    @SuppressLint("MissingPermission")
    suspend fun captureAndFuse(
        context: Context,
        isFrontCamera: Boolean,
        displayRotation: Int,
        estimatedMeanLuma: Float,
        manualSettings: CameraSettingsState,
        sensorCaps: SensorCapabilities?,
        onProgress: (String) -> Unit = {}
    ): RawCaptureOutcome = withContext(Dispatchers.Default) {
        val support = inspectRawSupport(context, isFrontCamera)
        val camId = support.cameraId
        if (!support.isSupported || camId == null) {
            return@withContext RawCaptureOutcome.Unavailable(support.statusLabel)
        }

        val hasCv = OpenCvComputationalEngine.ensureInitialized()
        if (!hasCv) {
            return@withContext RawCaptureOutcome.SessionError("OpenCV nativo não inicializou para revelar RAW")
        }

        val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val chars = runCatching { manager.getCameraCharacteristics(camId) }.getOrNull()
            ?: return@withContext RawCaptureOutcome.SessionError("Falha ao ler características da câmera ID $camId")

        val whiteLevel = (chars.get(CameraCharacteristics.SENSOR_INFO_WHITE_LEVEL) ?: 1023)
            .coerceAtLeast(255)
        val defaultBlack = chars.get(CameraCharacteristics.SENSOR_BLACK_LEVEL_PATTERN)
        val afModes = chars.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES) ?: IntArray(0)
        val bestAfMode = when {
            afModes.contains(CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE) ->
                CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE
            afModes.contains(CaptureRequest.CONTROL_AF_MODE_AUTO) ->
                CaptureRequest.CONTROL_AF_MODE_AUTO
            else -> CaptureRequest.CONTROL_AF_MODE_OFF
        }
        val aeModes = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_MODES) ?: IntArray(0)
        val capsArr = chars.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: IntArray(0)
        val canAeOff = capsArr.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR) &&
            aeModes.contains(CaptureRequest.CONTROL_AE_MODE_OFF)

        val freeMb = availableRamMb(context)
        val totalPixels = support.width.toLong() * support.height.toLong()
        val useFullBayer = freeMb >= MIN_FREE_RAM_FOR_FULL_BAYER_MB && totalPixels <= MAX_FULL_BAYER_PIXELS
        val targetFrames = chooseAdaptiveFrameCount(
            context = context,
            estimatedMeanLuma = estimatedMeanLuma,
            isManualExposure = manualSettings.isManualExposure
        )

        val thread = HandlerThread("LuminaSmartRaw").apply { start() }
        val handler = Handler(thread.looper)
        val reader = ImageReader.newInstance(support.width, support.height, ImageFormat.RAW_SENSOR, 2)

        var cameraDevice: CameraDevice? = null
        var captureSession: CameraCaptureSession? = null

        var bayerSum: IntArray? = null
        var bayerWeight: ShortArray? = null
        var superR: FloatArray? = null
        var superG: FloatArray? = null
        var superB: FloatArray? = null
        var superW: FloatArray? = null
        var refProxyMat: Mat? = null
        var refSharpness = 0.0
        var refNoiseSigma = 0.012f
        var rawW = support.width
        var rawH = support.height
        var halfW = rawW / 2
        var halfH = rawH / 2
        var framesCaptured = 0
        var framesFused = 0
        var refResult: TotalCaptureResult? = null
        var lockedIso: Int? = null
        var lockedShutterNs: Long? = null

        val pendingImagesByTs = ConcurrentHashMap<Long, Image>()
        val pendingResultsByTs = ConcurrentHashMap<Long, TotalCaptureResult>()
        val fifoImages = ConcurrentLinkedQueue<Image>()
        val fifoResults = ConcurrentLinkedQueue<TotalCaptureResult>()

        fun drainUnpairedResources() {
            pendingImagesByTs.values.forEach { runCatching { it.close() } }
            pendingImagesByTs.clear()
            while (true) {
                val leftover = fifoImages.poll() ?: break
                runCatching { leftover.close() }
            }
            pendingResultsByTs.clear()
            fifoResults.clear()
        }

        try {
            onProgress("Abrindo sensor RAW (ID $camId)...")
            // Retry seguro para eliminar corrida de fechamento do CameraX (ERROR_CAMERA_IN_USE)
            var lastOpenErr: String? = null
            for (attempt in 1..3) {
                val opened = openCameraWithResult(manager, camId, handler)
                if (opened.first != null) {
                    cameraDevice = opened.first
                    break
                }
                lastOpenErr = opened.second
                if (attempt < 3) delay(240L * attempt)
            }
            val activeDevice = cameraDevice
                ?: return@withContext RawCaptureOutcome.SessionError(
                    "Não foi possível abrir ID $camId: ${lastOpenErr ?: "câmera ocupada"}"
                )

            val sessionDeferred = CompletableDeferred<CameraCaptureSession?>()
            @Suppress("DEPRECATION")
            activeDevice.createCaptureSession(
                listOf(reader.surface),
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(session: CameraCaptureSession) {
                        sessionDeferred.complete(session)
                    }

                    override fun onConfigureFailed(session: CameraCaptureSession) {
                        if (!sessionDeferred.isCompleted) sessionDeferred.complete(null)
                    }
                },
                handler
            )
            captureSession = withTimeoutOrNull(4500L) { sessionDeferred.await() }
            val activeSession = captureSession
                ?: return@withContext RawCaptureOutcome.SessionError(
                    "Falha ao configurar sessão Camera2 RAW_SENSOR no ID $camId"
                )

            val useManual = manualSettings.isManualExposure &&
                canAeOff &&
                sensorCaps?.isoRange != null &&
                sensorCaps.exposureTimeRangeNs != null

            if (useManual) {
                lockedIso = manualSettings.requestedIso
                lockedShutterNs = manualSettings.requestedShutterNsFor(sensorCaps)
            } else {
                // 1. Warmup AE/AF descartando quadros imediatamente
                val warmupReady = CompletableDeferred<TotalCaptureResult?>()
                reader.setOnImageAvailableListener({ r ->
                    runCatching { r.acquireNextImage()?.close() }
                }, handler)
                val warmupReq = activeDevice.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                    addTarget(reader.surface)
                    set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                    set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                    set(CaptureRequest.CONTROL_AF_MODE, bestAfMode)
                }.build()
                var warmupFrames = 0
                runCatching {
                    activeSession.setRepeatingRequest(
                        warmupReq,
                        object : CameraCaptureSession.CaptureCallback() {
                            override fun onCaptureCompleted(
                                session: CameraCaptureSession,
                                request: CaptureRequest,
                                result: TotalCaptureResult
                            ) {
                                warmupFrames++
                                val ae = result.get(CaptureResult.CONTROL_AE_STATE)
                                val converged = ae == CaptureResult.CONTROL_AE_STATE_CONVERGED ||
                                    ae == CaptureResult.CONTROL_AE_STATE_FLASH_REQUIRED ||
                                    warmupFrames >= 7
                                if (converged && !warmupReady.isCompleted) {
                                    warmupReady.complete(result)
                                }
                            }
                        },
                        handler
                    )
                }
                val wRes = withTimeoutOrNull(1100L) { warmupReady.await() }
                runCatching { activeSession.stopRepeating() }
                if (canAeOff && wRes != null) {
                    lockedIso = wRes.get(CaptureResult.SENSOR_SENSITIVITY)
                    lockedShutterNs = wRes.get(CaptureResult.SENSOR_EXPOSURE_TIME)
                }
            }

            // 2. Aquisição e fusão STREAMING com pareamento exato por SENSOR_TIMESTAMP
            for (idx in 0 until targetFrames) {
                onProgress("RAW inteligente ${idx + 1}/$targetFrames...")
                val pairDeferred = CompletableDeferred<Pair<Image, TotalCaptureResult?>?>()
                var frameResultOnly: TotalCaptureResult? = null
                var frameImageOnly: Image? = null

                fun tryCompletePair(targetTs: Long?) {
                    if (pairDeferred.isCompleted) return
                    if (targetTs != null && targetTs > 0L) {
                        val im = pendingImagesByTs[targetTs]
                        val re = pendingResultsByTs[targetTs]
                        if (im != null && re != null) {
                            pendingImagesByTs.remove(targetTs)
                            pendingResultsByTs.remove(targetTs)
                            pairDeferred.complete(Pair(im, re))
                            return
                        }
                    }
                    val curIm = frameImageOnly
                    val curRe = frameResultOnly
                    if (curIm != null && curRe != null) {
                        pairDeferred.complete(Pair(curIm, curRe))
                    }
                }

                reader.setOnImageAvailableListener({ r ->
                    val im = runCatching { r.acquireNextImage() }.getOrNull() ?: return@setOnImageAvailableListener
                    if (pairDeferred.isCompleted) {
                        runCatching { im.close() }
                        return@setOnImageAvailableListener
                    }
                    val ts = im.timestamp
                    if (ts > 0L) {
                        pendingImagesByTs[ts] = im
                        tryCompletePair(ts)
                    } else {
                        fifoImages.offer(im)
                    }
                    frameImageOnly = im
                    tryCompletePair(null)
                }, handler)

                val reqBuilder = activeDevice.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                    addTarget(reader.surface)
                    set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                    set(CaptureRequest.CONTROL_AF_MODE, bestAfMode)
                    set(
                        CaptureRequest.STATISTICS_LENS_SHADING_MAP_MODE,
                        CaptureRequest.STATISTICS_LENS_SHADING_MAP_MODE_ON
                    )
                    if (lockedIso != null && lockedShutterNs != null && canAeOff) {
                        set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
                        set(CaptureRequest.SENSOR_SENSITIVITY, lockedIso)
                        set(CaptureRequest.SENSOR_EXPOSURE_TIME, lockedShutterNs)
                        set(CaptureRequest.SENSOR_FRAME_DURATION, max(lockedShutterNs!!, 33_333_333L))
                    } else {
                        set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                        set(CaptureRequest.CONTROL_AE_LOCK, idx > 0)
                    }
                }

                val captureOk = runCatching {
                    activeSession.capture(
                        reqBuilder.build(),
                        object : CameraCaptureSession.CaptureCallback() {
                            override fun onCaptureCompleted(
                                session: CameraCaptureSession,
                                request: CaptureRequest,
                                result: TotalCaptureResult
                            ) {
                                if (pairDeferred.isCompleted) return
                                val ts = result.get(CaptureResult.SENSOR_TIMESTAMP) ?: 0L
                                if (ts > 0L) {
                                    pendingResultsByTs[ts] = result
                                    tryCompletePair(ts)
                                } else {
                                    fifoResults.offer(result)
                                }
                                frameResultOnly = result
                                tryCompletePair(null)
                            }
                        },
                        handler
                    )
                    true
                }.getOrDefault(false)

                if (!captureOk) {
                    drainUnpairedResources()
                    continue
                }

                val paired = withTimeoutOrNull(4500L) { pairDeferred.await() }
                val img = paired?.first ?: fifoImages.poll() ?: frameImageOnly
                val res = paired?.second ?: fifoResults.poll() ?: frameResultOnly

                if (img == null) {
                    drainUnpairedResources()
                    continue
                }

                // Fecha SEMPRE o Image imediatamente após incorporar no acumulador
                img.use { rawImage ->
                    val plane = rawImage.planes.getOrNull(0) ?: return@use
                    val buf = plane.buffer.apply { order(ByteOrder.LITTLE_ENDIAN); rewind() }
                    val rowStrideShorts = plane.rowStride / 2
                    val pixelStrideShorts = (plane.pixelStride / 2).coerceAtLeast(1)
                    rawW = rawImage.width
                    rawH = rawImage.height
                    halfW = rawW / 2
                    halfH = rawH / 2
                    framesCaptured++

                    val blackLevels = readBlackLevels(res, defaultBlack)
                    val meanBlack = blackLevels.average().toFloat()
                    val whiteMinusBlack = (whiteLevel - meanBlack).coerceAtLeast(128f)
                    val cfaOffsets = cfaChannelOffsets(support.cfaPattern)

                    // Constrói proxy leve com leitura respeitando black level por canal
                    val step = if (max(halfW, halfH) > 960) 2 else 1
                    val pW = (halfW / step).coerceAtLeast(32)
                    val pH = (halfH / step).coerceAtLeast(32)
                    val proxy = FloatArray(pW * pH)
                    val shortRow = ShortArray(rowStrideShorts)

                    var sumProxy = 0.0
                    var py = 0
                    while (py < pH) {
                        val yRowEven = (py * step * 2).coerceAtMost(rawH - 2)
                        buf.position(yRowEven * plane.rowStride)
                        val readN = min(rowStrideShorts, buf.remaining() / 2)
                        buf.asShortBuffer().get(shortRow, 0, readN)
                        val yParity = (yRowEven and 1) shl 1
                        var px = 0
                        val pBase = py * pW
                        while (px < pW) {
                            val xEven = (px * step * 2).coerceAtMost(rawW - 2)
                            val rawIdx = xEven * pixelStrideShorts
                            val v = if (rawIdx < readN) (shortRow[rawIdx].toInt() and 0xFFFF) else 0
                            val bl = blackLevels[yParity or (xEven and 1)]
                            val norm = ((v - bl) / whiteMinusBlack).coerceIn(0f, 1f)
                            proxy[pBase + px] = norm
                            sumProxy += norm
                            px++
                        }
                        py++
                    }

                    val frameSharp = computeProxySharpness(proxy, pW, pH)

                    if (framesFused == 0) {
                        refResult = res
                        refProxyMat = floatArrayToMat(proxy, pW, pH)
                        refSharpness = frameSharp
                        refNoiseSigma = estimateProxyNoiseSigma(proxy, pW, pH, (sumProxy / proxy.size).toFloat())

                        if (useFullBayer) {
                            val bSum = IntArray(rawW * rawH)
                            val bWgt = ShortArray(rawW * rawH)
                            val rowShorts = ShortArray(rowStrideShorts)
                            val refW = 10
                            for (y in 0 until rawH) {
                                buf.position(y * plane.rowStride)
                                val shortsToRead = min(rowStrideShorts, buf.remaining() / 2)
                                buf.asShortBuffer().get(rowShorts, 0, shortsToRead)
                                val base = y * rawW
                                val yParity = (y and 1) shl 1
                                for (x in 0 until rawW) {
                                    val idxRaw = x * pixelStrideShorts
                                    val rawVal = if (idxRaw < shortsToRead) (rowShorts[idxRaw].toInt() and 0xFFFF) else 0
                                    val bl = blackLevels[yParity or (x and 1)]
                                    val clean = (rawVal - bl).coerceIn(0f, whiteMinusBlack).roundToInt()
                                    bSum[base + x] = clean * refW
                                    bWgt[base + x] = refW.toShort()
                                }
                            }
                            bayerSum = bSum
                            bayerWeight = bWgt
                        } else {
                            val count = halfW * halfH
                            val sR = FloatArray(count)
                            val sG = FloatArray(count)
                            val sB = FloatArray(count)
                            val sW = FloatArray(count)
                            val row0 = ShortArray(rowStrideShorts)
                            val row1 = ShortArray(rowStrideShorts)
                            for (hy in 0 until halfH) {
                                val y0 = hy * 2
                                val y1 = y0 + 1
                                buf.position(y0 * plane.rowStride)
                                val r0n = min(rowStrideShorts, buf.remaining() / 2)
                                buf.asShortBuffer().get(row0, 0, r0n)
                                buf.position(y1 * plane.rowStride)
                                val r1n = min(rowStrideShorts, buf.remaining() / 2)
                                buf.asShortBuffer().get(row1, 0, r1n)
                                val base = hy * halfW
                                for (hx in 0 until halfW) {
                                    val x0 = hx * 2 * pixelStrideShorts
                                    val x1 = (hx * 2 + 1) * pixelStrideShorts
                                    val v00 = if (x0 < r0n) (row0[x0].toInt() and 0xFFFF) else 0
                                    val v01 = if (x1 < r0n) (row0[x1].toInt() and 0xFFFF) else 0
                                    val v10 = if (x0 < r1n) (row1[x0].toInt() and 0xFFFF) else 0
                                    val v11 = if (x1 < r1n) (row1[x1].toInt() and 0xFFFF) else 0
                                    val (rVal, gVal, bVal) = extractSuperpixelRgb(
                                        v00, v01, v10, v11, blackLevels, cfaOffsets, whiteMinusBlack
                                    )
                                    sR[base + hx] = rVal * 1.4f
                                    sG[base + hx] = gVal * 1.4f
                                    sB[base + hx] = bVal * 1.4f
                                    sW[base + hx] = 1.4f
                                }
                            }
                            superR = sR
                            superG = sG
                            superB = sB
                            superW = sW
                        }
                        framesFused = 1
                    } else {
                        if (refSharpness > 1e-6 && frameSharp < refSharpness * 0.58) {
                            return@use
                        }
                        val curMat = floatArrayToMat(proxy, pW, pH)
                        val shift = try {
                            estimateTranslationPx(refProxyMat!!, curMat)
                        } finally {
                            runCatching { curMat.release() }
                        }
                        val maxShiftPx = pW * 0.055
                        if (abs(shift.first) > maxShiftPx || abs(shift.second) > maxShiftPx) {
                            return@use
                        }

                        // Deslocamento PAR em pixels Bayer para preservar fase R/Gr/Gb/B
                        val dxRaw = ((shift.first * step * 2.0) / 2.0).roundToInt() * 2
                        val dyRaw = ((shift.second * step * 2.0) / 2.0).roundToInt() * 2
                        val noiseThreshold = (refNoiseSigma * whiteMinusBlack * 2.5f).coerceAtLeast(16f)

                        val curBayerSum = bayerSum
                        val curBayerWeight = bayerWeight
                        val curSuperR = superR
                        val curSuperG = superG
                        val curSuperB = superB
                        val curSuperW = superW

                        if (useFullBayer && curBayerSum != null && curBayerWeight != null) {
                            val rowShorts = ShortArray(rowStrideShorts)
                            val inv2Sig2 = 1.0f / (2.0f * noiseThreshold * noiseThreshold)
                            for (y in 0 until rawH) {
                                val srcY = y - dyRaw
                                if (srcY < 0 || srcY >= rawH) continue
                                buf.position(srcY * plane.rowStride)
                                val shortsToRead = min(rowStrideShorts, buf.remaining() / 2)
                                buf.asShortBuffer().get(rowShorts, 0, shortsToRead)
                                val base = y * rawW
                                val yParity = (y and 1) shl 1
                                for (x in 0 until rawW) {
                                    val srcX = x - dxRaw
                                    if (srcX < 0 || srcX >= rawW) continue
                                    val idxRaw = srcX * pixelStrideShorts
                                    val rawVal = if (idxRaw < shortsToRead) (rowShorts[idxRaw].toInt() and 0xFFFF) else 0
                                    val bl = blackLevels[yParity or (x and 1)]
                                    val clean = (rawVal - bl).coerceIn(0f, whiteMinusBlack).roundToInt()
                                    val refEst = curBayerSum[base + x] / max(curBayerWeight[base + x].toInt(), 1)
                                    val diff = (clean - refEst).toFloat()
                                    val gW = exp(-(diff * diff) * inv2Sig2)
                                    val iW = (gW * 10f).roundToInt().coerceIn(0, 10)
                                    if (iW > 0) {
                                        curBayerSum[base + x] += clean * iW
                                        curBayerWeight[base + x] = (curBayerWeight[base + x] + iW)
                                            .coerceAtMost(32000).toShort()
                                    }
                                }
                            }
                        } else if (curSuperR != null && curSuperG != null && curSuperB != null && curSuperW != null) {
                            val dxHalf = dxRaw / 2
                            val dyHalf = dyRaw / 2
                            val row0 = ShortArray(rowStrideShorts)
                            val row1 = ShortArray(rowStrideShorts)
                            val sigNorm = (refNoiseSigma * 2.5f).coerceAtLeast(0.025f)
                            val inv2Sig2 = 1.0f / (2.0f * sigNorm * sigNorm)
                            for (hy in 0 until halfH) {
                                val srcHy = hy - dyHalf
                                if (srcHy < 0 || srcHy >= halfH) continue
                                val y0 = srcHy * 2
                                val y1 = y0 + 1
                                buf.position(y0 * plane.rowStride)
                                val r0n = min(rowStrideShorts, buf.remaining() / 2)
                                buf.asShortBuffer().get(row0, 0, r0n)
                                buf.position(y1 * plane.rowStride)
                                val r1n = min(rowStrideShorts, buf.remaining() / 2)
                                buf.asShortBuffer().get(row1, 0, r1n)
                                val base = hy * halfW
                                for (hx in 0 until halfW) {
                                    val srcHx = hx - dxHalf
                                    if (srcHx < 0 || srcHx >= halfW) continue
                                    val x0 = srcHx * 2 * pixelStrideShorts
                                    val x1 = (srcHx * 2 + 1) * pixelStrideShorts
                                    val v00 = if (x0 < r0n) (row0[x0].toInt() and 0xFFFF) else 0
                                    val v01 = if (x1 < r0n) (row0[x1].toInt() and 0xFFFF) else 0
                                    val v10 = if (x0 < r1n) (row1[x0].toInt() and 0xFFFF) else 0
                                    val v11 = if (x1 < r1n) (row1[x1].toInt() and 0xFFFF) else 0
                                    val (rVal, gVal, bVal) = extractSuperpixelRgb(
                                        v00, v01, v10, v11, blackLevels, cfaOffsets, whiteMinusBlack
                                    )
                                    val invW = 1.0f / curSuperW[base + hx].coerceAtLeast(0.01f)
                                    val dg = gVal - (curSuperG[base + hx] * invW)
                                    val dr = rVal - (curSuperR[base + hx] * invW)
                                    val db = bVal - (curSuperB[base + hx] * invW)
                                    val d2 = (dr * dr + 2f * dg * dg + db * db) * 0.25f
                                    val wgt = exp(-d2 * inv2Sig2).coerceIn(0f, 1f)
                                    if (wgt > 0.04f) {
                                        curSuperR[base + hx] += rVal * wgt
                                        curSuperG[base + hx] += gVal * wgt
                                        curSuperB[base + hx] += bVal * wgt
                                        curSuperW[base + hx] += wgt
                                    }
                                }
                            }
                        }
                        framesFused++
                    }
                }
                drainUnpairedResources()
            }

            runCatching { refProxyMat?.release() }
            refProxyMat = null
            runCatching { captureSession?.close() }
            captureSession = null
            runCatching { cameraDevice?.close() }
            cameraDevice = null
            runCatching { reader.close() }

            if (framesFused == 0) {
                return@withContext RawCaptureOutcome.SessionError(
                    "Nenhum quadro RAW válido foi recebido pelo sensor ID $camId"
                )
            }

            onProgress("Revelando RAW linear ($framesFused quadros)...")
            val wbGains = readWhiteBalanceGains(refResult)
            val ccmMatrix = readColorCorrectionMatrix(refResult)
            val lensShadingMap = refResult?.get(CaptureResult.STATISTICS_LENS_SHADING_CORRECTION_MAP)
            val blackLevelsForScale = readBlackLevels(refResult, defaultBlack)
            val whiteMinusBlack = (whiteLevel - blackLevelsForScale.average().toFloat()).coerceAtLeast(128f)
            val isoUsed = refResult?.get(CaptureResult.SENSOR_SENSITIVITY) ?: lockedIso
            val orientationDeg = computeJpegRotation(chars, displayRotation)

            val finalBayerSum = bayerSum
            val finalBayerWeight = bayerWeight
            val finalSuperR = superR
            val finalSuperG = superG
            val finalSuperB = superB
            val finalSuperW = superW

            val developedBitmap: Bitmap = (if (useFullBayer && finalBayerSum != null && finalBayerWeight != null) {
                developFullBayer(
                    bayerSum = finalBayerSum,
                    bayerWeight = finalBayerWeight,
                    width = rawW,
                    height = rawH,
                    whiteMinusBlack = whiteMinusBlack,
                    cfaPattern = support.cfaPattern,
                    wbGains = wbGains,
                    ccm = ccmMatrix,
                    lensShadingMap = lensShadingMap,
                    iso = isoUsed,
                    orientationDeg = orientationDeg,
                    mirrorHorizontal = isFrontCamera
                )
            } else if (finalSuperR != null && finalSuperG != null && finalSuperB != null && finalSuperW != null) {
                developSuperpixelRgb(
                    sumR = finalSuperR,
                    sumG = finalSuperG,
                    sumB = finalSuperB,
                    sumW = finalSuperW,
                    width = halfW,
                    height = halfH,
                    wbGains = wbGains,
                    ccm = ccmMatrix,
                    iso = isoUsed,
                    orientationDeg = orientationDeg,
                    mirrorHorizontal = isFrontCamera
                )
            } else {
                null
            }) ?: return@withContext RawCaptureOutcome.SessionError("Falha na revelação OpenCV do buffer RAW")

            val lastLoc = getLastKnownLocationIfPermitted(context)
            val exif = SmartRawExifMeta(
                iso = isoUsed,
                exposureTimeNs = refResult?.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: lockedShutterNs,
                aperture = refResult?.get(CaptureResult.LENS_APERTURE),
                focalLengthMm = refResult?.get(CaptureResult.LENS_FOCAL_LENGTH),
                exposureModeLabel = if (useManual) "MANUAL" else "AUTO",
                dateTimeOriginal = SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).format(Date()),
                latitude = lastLoc?.first,
                longitude = lastLoc?.second,
                altitude = lastLoc?.third
            )

            return@withContext RawCaptureOutcome.Success(
                SmartRawCaptureResult(
                    bitmap = developedBitmap,
                    framesCaptured = framesCaptured,
                    framesFused = framesFused,
                    usedTrueRawSensor = true,
                    usedFullResBayer = useFullBayer,
                    usedLensShadingMap = lensShadingMap != null,
                    usedColorMatrix = ccmMatrix != null,
                    exifMeta = exif,
                    pathNote = if (useFullBayer) {
                        "RAW_SENSOR Bayer ($framesFused/$framesCaptured quadros, CCM=${ccmMatrix != null}, LSC=${lensShadingMap != null})"
                    } else {
                        "RAW_SENSOR superpixel econômico ($framesFused/$framesCaptured quadros)"
                    }
                )
            )
        } catch (t: Throwable) {
            RawCaptureOutcome.SessionError("Exceção RAW: ${t.message ?: t.javaClass.simpleName}")
        } finally {
            drainUnpairedResources()
            runCatching { refProxyMat?.release() }
            runCatching { captureSession?.close() }
            runCatching { cameraDevice?.close() }
            runCatching { reader.close() }
            runCatching { thread.quitSafely() }
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun openCameraWithResult(
        manager: CameraManager,
        cameraId: String,
        handler: Handler
    ): Pair<CameraDevice?, String?> {
        val def = CompletableDeferred<Pair<CameraDevice?, String?>>()
        try {
            manager.openCamera(cameraId, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    if (!def.isCompleted) def.complete(Pair(camera, null))
                    else camera.close()
                }

                override fun onDisconnected(camera: CameraDevice) {
                    camera.close()
                    if (!def.isCompleted) def.complete(Pair(null, "câmera desconectada"))
                }

                override fun onError(camera: CameraDevice, error: Int) {
                    camera.close()
                    val label = when (error) {
                        ERROR_CAMERA_IN_USE -> "câmera em uso (CAMERA_IN_USE)"
                        ERROR_MAX_CAMERAS_IN_USE -> "limite de câmeras abertas"
                        ERROR_CAMERA_DISABLED -> "câmera desativada pela política"
                        ERROR_CAMERA_DEVICE -> "erro no dispositivo Camera2"
                        ERROR_CAMERA_SERVICE -> "erro no serviço Camera2"
                        else -> "código $error"
                    }
                    if (!def.isCompleted) def.complete(Pair(null, label))
                }
            }, handler)
        } catch (e: CameraAccessException) {
            return Pair(null, "CameraAccessException (${e.reason})")
        } catch (t: Throwable) {
            return Pair(null, t.message ?: t.javaClass.simpleName)
        }
        return withTimeoutOrNull(4500L) { def.await() } ?: Pair(null, "tempo esgotado ao abrir câmera")
    }

    private fun developFullBayer(
        bayerSum: IntArray,
        bayerWeight: ShortArray,
        width: Int,
        height: Int,
        whiteMinusBlack: Float,
        cfaPattern: Int,
        wbGains: FloatArray,
        ccm: FloatArray?,
        lensShadingMap: LensShadingMap?,
        iso: Int?,
        orientationDeg: Int,
        mirrorHorizontal: Boolean
    ): Bitmap? {
        val bayer16 = Mat(height, width, CvType.CV_16UC1)
        val rgb16 = Mat()
        val rgb32 = Mat()
        val srgb8 = Mat()
        val rgba8 = Mat()
        return try {
            val scaleTo16 = 65535.0f / whiteMinusBlack.coerceAtLeast(128f)
            val linearShorts = ShortArray(width * height)
            val lscCols = lensShadingMap?.columnCount ?: 0
            val lscRows = lensShadingMap?.rowCount ?: 0
            val hasLsc = lensShadingMap != null && lscCols >= 2 && lscRows >= 2

            for (y in 0 until height) {
                val base = y * width
                val vNorm = if (hasLsc) y.toFloat() / max(height - 1, 1) else 0f
                val yParity = (y and 1) shl 1
                for (x in 0 until width) {
                    val idx = base + x
                    val w = max(bayerWeight[idx].toInt(), 1)
                    var linear = (bayerSum[idx].toFloat() / w) * scaleTo16
                    if (hasLsc && lensShadingMap != null) {
                        val uNorm = x.toFloat() / max(width - 1, 1)
                        val chIdx = yParity or (x and 1) // 0..3 matching RGGB/phase gain channel
                        val gain = sampleLensShadingGain(lensShadingMap, uNorm, vNorm, chIdx)
                        linear *= gain
                    }
                    linearShorts[idx] = linear.roundToInt().coerceIn(0, 65535).toShort()
                }
            }

            // 1. Correção de pixels quentes/mortos no domínio Bayer ANTES do demosaicing
            //    (evita cruzes coloridas em estrelas/sombras/cabelos!)
            suppressBayerDefectPixels(linearShorts, width, height)

            bayer16.put(0, 0, linearShorts)

            // 2. Demosaicing edge-aware em 16 bits (fallback seguro se variante _EA não existir)
            val bayerEaCode = when (cfaPattern) {
                CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_GRBG -> Imgproc.COLOR_BayerGR2RGB_EA
                CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_GBRG -> Imgproc.COLOR_BayerGB2RGB_EA
                CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_BGGR -> Imgproc.COLOR_BayerBG2RGB_EA
                else -> Imgproc.COLOR_BayerRG2RGB_EA
            }
            val bayerStdCode = when (cfaPattern) {
                CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_GRBG -> Imgproc.COLOR_BayerGR2RGB
                CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_GBRG -> Imgproc.COLOR_BayerGB2RGB
                CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_BGGR -> Imgproc.COLOR_BayerBG2RGB
                else -> Imgproc.COLOR_BayerRG2RGB
            }
            try {
                Imgproc.cvtColor(bayer16, rgb16, bayerEaCode)
            } catch (_: Throwable) {
                Imgproc.cvtColor(bayer16, rgb16, bayerStdCode)
            }
            bayer16.release()

            rgb16.convertTo(rgb32, CvType.CV_32FC3, 1.0 / 65535.0)
            rgb16.release()

            // 3. Balanço de branco linear + CCM 3×3 real + roll-off fílmico + gama sRGB
            applyWbCcmAndFilmicTone(rgb32, wbGains, ccm)
            rgb32.convertTo(srgb8, CvType.CV_8UC3, 255.0)
            rgb32.release()

            // 4. Remove moiré cromático / zíper residual do demosaicing sem borrar detalhes
            PhotographicSignalProcessor.suppressDemosaicChromaArtifactsInRgb8(srgb8, iso)

            val oriented = orientMat(srgb8, orientationDeg, mirrorHorizontal)
            Imgproc.cvtColor(oriented, rgba8, Imgproc.COLOR_RGB2RGBA)
            if (oriented !== srgb8) oriented.release()

            Bitmap.createBitmap(rgba8.cols(), rgba8.rows(), Bitmap.Config.ARGB_8888).also {
                Utils.matToBitmap(rgba8, it)
            }
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { bayer16.release() }
            runCatching { rgb16.release() }
            runCatching { rgb32.release() }
            runCatching { srgb8.release() }
            runCatching { rgba8.release() }
        }
    }

    /**
     * Detecta e corrige pixels defeituosos (brancos quentes e escuros mortos) usando apenas
     * os 4 vizinhos do MESMO canal de cor Bayer (distância ±2). Zero borramento em bordas!
     */
    private fun suppressBayerDefectPixels(bayer: ShortArray, w: Int, h: Int) {
        for (y in 2 until h - 2) {
            val row = y * w
            val rowUp = (y - 2) * w
            val rowDn = (y + 2) * w
            for (x in 2 until w - 2) {
                val idx = row + x
                val c = bayer[idx].toInt() and 0xFFFF
                val n1 = bayer[row + x - 2].toInt() and 0xFFFF
                val n2 = bayer[row + x + 2].toInt() and 0xFFFF
                val n3 = bayer[rowUp + x].toInt() and 0xFFFF
                val n4 = bayer[rowDn + x].toInt() and 0xFFFF
                val nMin = min(min(n1, n2), min(n3, n4))
                val nMax = max(max(n1, n2), max(n3, n4))
                val avg = (n1 + n2 + n3 + n4) shr 2
                // Limiar adaptativo protege highlights reais e só corrige outliers isolados
                val margin = max(2400, (avg * 0.45f).toInt())
                if (c > nMax + margin || c < nMin - margin) {
                    bayer[idx] = avg.coerceIn(0, 65535).toShort()
                }
            }
        }
    }

    private fun sampleLensShadingGain(
        map: LensShadingMap,
        uNorm: Float,
        vNorm: Float,
        channel: Int
    ): Float {
        val cols = map.columnCount
        val rows = map.rowCount
        val fx = (uNorm * (cols - 1)).coerceIn(0f, (cols - 1).toFloat())
        val fy = (vNorm * (rows - 1)).coerceIn(0f, (rows - 1).toFloat())
        val x0 = fx.toInt().coerceIn(0, cols - 1)
        val y0 = fy.toInt().coerceIn(0, rows - 1)
        val x1 = (x0 + 1).coerceAtMost(cols - 1)
        val y1 = (y0 + 1).coerceAtMost(rows - 1)
        val tx = fx - x0
        val ty = fy - y0
        val g00 = map.getGainFactor(channel, x0, y0)
        val g10 = map.getGainFactor(channel, x1, y0)
        val g01 = map.getGainFactor(channel, x0, y1)
        val g11 = map.getGainFactor(channel, x1, y1)
        val top = g00 + (g10 - g00) * tx
        val bot = g01 + (g11 - g01) * tx
        return (top + (bot - top) * ty).coerceIn(0.85f, 3.2f)
    }

    private fun developSuperpixelRgb(
        sumR: FloatArray,
        sumG: FloatArray,
        sumB: FloatArray,
        sumW: FloatArray,
        width: Int,
        height: Int,
        wbGains: FloatArray,
        ccm: FloatArray?,
        iso: Int?,
        orientationDeg: Int,
        mirrorHorizontal: Boolean
    ): Bitmap? {
        val rgb32 = Mat(height, width, CvType.CV_32FC3)
        val srgb8 = Mat()
        val rgba8 = Mat()
        return try {
            val data = FloatArray(width * height * 3)
            for (i in sumW.indices) {
                val invW = 1.0f / sumW[i].coerceAtLeast(0.01f)
                val base = i * 3
                data[base] = (sumR[i] * invW).coerceIn(0f, 1f)
                data[base + 1] = (sumG[i] * invW).coerceIn(0f, 1f)
                data[base + 2] = (sumB[i] * invW).coerceIn(0f, 1f)
            }
            rgb32.put(0, 0, data)
            applyWbCcmAndFilmicTone(rgb32, wbGains, ccm)
            rgb32.convertTo(srgb8, CvType.CV_8UC3, 255.0)
            rgb32.release()

            PhotographicSignalProcessor.suppressDemosaicChromaArtifactsInRgb8(srgb8, iso)

            val oriented = orientMat(srgb8, orientationDeg, mirrorHorizontal)
            Imgproc.cvtColor(oriented, rgba8, Imgproc.COLOR_RGB2RGBA)
            if (oriented !== srgb8) oriented.release()

            Bitmap.createBitmap(rgba8.cols(), rgba8.rows(), Bitmap.Config.ARGB_8888).also {
                Utils.matToBitmap(rgba8, it)
            }
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { rgb32.release() }
            runCatching { srgb8.release() }
            runCatching { rgba8.release() }
        }
    }

    /**
     * Balanço de branco linear + Matriz de Correção de Cor (CCM 3×3 Camera2)
     * + roll-off fílmico Reinhard + codificação gama sRGB exata.
     */
    private fun applyWbCcmAndFilmicTone(
        rgb32: Mat,
        wbGains: FloatArray,
        ccm: FloatArray?
    ) {
        val rGain = wbGains[0].coerceIn(0.65f, 3.2f)
        val gGain = wbGains[1].coerceIn(0.65f, 2.0f)
        val bGain = wbGains[2].coerceIn(0.65f, 3.2f)
        val minG = min(rGain, min(gGain, bGain)).coerceAtLeast(0.1f)
        val nr = rGain / minG
        val ng = gGain / minG
        val nb = bGain / minG

        val rows = rgb32.rows()
        val cols = rgb32.cols()
        val rowBuf = FloatArray(cols * 3)

        var sampleSum = 0.0
        var sampleCount = 0
        val sampleStepY = max(rows / 32, 1)
        val sampleStepX = max(cols / 32, 1)
        for (y in 0 until rows step sampleStepY) {
            rgb32.get(y, 0, rowBuf)
            for (x in 0 until cols step sampleStepX) {
                val base = x * 3
                val lum = 0.2126 * rowBuf[base] * nr +
                    0.7152 * rowBuf[base + 1] * ng +
                    0.0722 * rowBuf[base + 2] * nb
                sampleSum += lum
                sampleCount++
            }
        }
        val meanLum = (sampleSum / max(sampleCount, 1)).toFloat().coerceIn(0.02f, 0.78f)
        val autoGain = (0.20f / meanLum).coerceIn(0.75f, 2.6f)

        val useCcm = ccm != null && ccm.size == 9
        val m00 = if (useCcm) ccm!![0] else 1f
        val m01 = if (useCcm) ccm!![1] else 0f
        val m02 = if (useCcm) ccm!![2] else 0f
        val m10 = if (useCcm) ccm!![3] else 0f
        val m11 = if (useCcm) ccm!![4] else 1f
        val m12 = if (useCcm) ccm!![5] else 0f
        val m20 = if (useCcm) ccm!![6] else 0f
        val m21 = if (useCcm) ccm!![7] else 0f
        val m22 = if (useCcm) ccm!![8] else 1f

        val invGamma = 1.0f / 2.2f
        for (y in 0 until rows) {
            rgb32.get(y, 0, rowBuf)
            for (x in 0 until cols) {
                val base = x * 3
                val cr = (rowBuf[base] * nr * autoGain).coerceAtLeast(0f)
                val cg = (rowBuf[base + 1] * ng * autoGain).coerceAtLeast(0f)
                val cb = (rowBuf[base + 2] * nb * autoGain).coerceAtLeast(0f)

                var r = (m00 * cr + m01 * cg + m02 * cb).coerceAtLeast(0f)
                var g = (m10 * cr + m11 * cg + m12 * cb).coerceAtLeast(0f)
                var b = (m20 * cr + m21 * cg + m22 * cb).coerceAtLeast(0f)

                // Roll-off suave Reinhard preserva detalhes em céu e nuvens
                r = r / (1.0f + r * 0.34f)
                g = g / (1.0f + g * 0.34f)
                b = b / (1.0f + b * 0.34f)

                rowBuf[base] = encodeSrgb(r, invGamma)
                rowBuf[base + 1] = encodeSrgb(g, invGamma)
                rowBuf[base + 2] = encodeSrgb(b, invGamma)
            }
            rgb32.put(y, 0, rowBuf)
        }
    }

    private fun readColorCorrectionMatrix(result: TotalCaptureResult?): FloatArray? {
        val ccm: ColorSpaceTransform = result?.get(CaptureResult.COLOR_CORRECTION_TRANSFORM) ?: return null
        return runCatching {
            val out = FloatArray(9)
            for (r in 0..2) {
                var rowSum = 0f
                for (c in 0..2) {
                    val v = ccm.getElement(c, r).toFloat()
                    if (!v.isFinite()) return null
                    out[r * 3 + c] = v
                    rowSum += v
                }
                // Descarta matrizes degeneradas/inconsistentes
                if (rowSum !in 0.4f..1.8f) return null
            }
            out
        }.getOrNull()
    }

    private fun encodeSrgb(linear: Float, invGamma: Float): Float {
        val x = linear.coerceIn(0f, 1f)
        return if (x <= 0.0031308f) x * 12.92f else (1.055f * x.pow(invGamma) - 0.055f).coerceIn(0f, 1f)
    }

    private fun orientMat(src: Mat, degrees: Int, mirrorH: Boolean): Mat {
        val rotated = when (degrees % 360) {
            90 -> Mat().also { Core.rotate(src, it, Core.ROTATE_90_CLOCKWISE) }
            180 -> Mat().also { Core.rotate(src, it, Core.ROTATE_180) }
            270 -> Mat().also { Core.rotate(src, it, Core.ROTATE_90_COUNTERCLOCKWISE) }
            else -> src
        }
        return if (mirrorH) {
            Mat().also {
                Core.flip(rotated, it, 1)
                if (rotated !== src) rotated.release()
            }
        } else rotated
    }

    private fun estimateTranslationPx(refMat: Mat, curMat: Mat): Pair<Double, Double> {
        return runCatching {
            val shift = Imgproc.phaseCorrelate(refMat, curMat)
            Pair(shift.x, shift.y)
        }.getOrDefault(Pair(0.0, 0.0))
    }

    private fun floatArrayToMat(data: FloatArray, w: Int, h: Int): Mat {
        return Mat(h, w, CvType.CV_32FC1).apply { put(0, 0, data) }
    }

    private fun computeProxySharpness(data: FloatArray, w: Int, h: Int): Double {
        var sum = 0.0
        var n = 0
        for (y in 1 until h - 1 step 2) {
            val row = y * w
            for (x in 1 until w - 1 step 2) {
                val gx = data[row + x + 1] - data[row + x - 1]
                val gy = data[row + w + x] - data[row - w + x]
                sum += gx * gx + gy * gy
                n++
            }
        }
        return if (n == 0) 0.0 else sum / n
    }

    private fun estimateProxyNoiseSigma(data: FloatArray, w: Int, h: Int, meanLuma: Float): Float {
        var sum = 0.0
        var n = 0
        for (y in 2 until h - 2 step 4) {
            val row = y * w
            for (x in 2 until w - 2 step 4) {
                val lap = abs(
                    4f * data[row + x] -
                        data[row + x - 1] - data[row + x + 1] -
                        data[row - w + x] - data[row + w + x]
                )
                if (lap < 0.08f) {
                    sum += lap
                    n++
                }
            }
        }
        val mad = if (n > 0) (sum / n).toFloat() * 0.35f else 0.012f
        val lowLightBoost = if (meanLuma < 0.15f) 1.35f else 1.0f
        return (mad * lowLightBoost).coerceIn(0.006f, 0.06f)
    }

    private fun readBlackLevels(result: TotalCaptureResult?, fallback: BlackLevelPattern?): FloatArray {
        val dynamic = result?.get(CaptureResult.SENSOR_DYNAMIC_BLACK_LEVEL)
        if (dynamic != null && dynamic.size >= 4) {
            return floatArrayOf(dynamic[0], dynamic[1], dynamic[2], dynamic[3])
        }
        if (fallback != null) {
            val arr = IntArray(4)
            fallback.copyTo(arr, 0)
            return floatArrayOf(arr[0].toFloat(), arr[1].toFloat(), arr[2].toFloat(), arr[3].toFloat())
        }
        return floatArrayOf(64f, 64f, 64f, 64f)
    }

    private fun readWhiteBalanceGains(result: TotalCaptureResult?): FloatArray {
        val gains: RggbChannelVector? = result?.get(CaptureResult.COLOR_CORRECTION_GAINS)
        if (gains != null) {
            val gAvg = ((gains.greenEven + gains.greenOdd) * 0.5f).coerceAtLeast(0.1f)
            return floatArrayOf(gains.red, gAvg, gains.blue)
        }
        return floatArrayOf(1.65f, 1.0f, 1.55f)
    }

    private fun cfaChannelOffsets(cfaPattern: Int): IntArray {
        return when (cfaPattern) {
            CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_GRBG -> intArrayOf(1, 0, 2, 1)
            CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_GBRG -> intArrayOf(1, 2, 0, 1)
            CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_BGGR -> intArrayOf(2, 1, 1, 0)
            else -> intArrayOf(0, 1, 1, 2)
        }
    }

    private fun extractSuperpixelRgb(
        v00: Int,
        v01: Int,
        v10: Int,
        v11: Int,
        blackLevels: FloatArray,
        cfaOffsets: IntArray,
        whiteMinusBlack: Float
    ): Triple<Float, Float, Float> {
        val vals = floatArrayOf(
            ((v00 - blackLevels[0]) / whiteMinusBlack).coerceIn(0f, 1f),
            ((v01 - blackLevels[1]) / whiteMinusBlack).coerceIn(0f, 1f),
            ((v10 - blackLevels[2]) / whiteMinusBlack).coerceIn(0f, 1f),
            ((v11 - blackLevels[3]) / whiteMinusBlack).coerceIn(0f, 1f)
        )
        var r = 0f; var g = 0f; var b = 0f; var gCount = 0
        for (k in 0..3) {
            when (cfaOffsets[k]) {
                0 -> r = vals[k]
                1 -> { g += vals[k]; gCount++ }
                2 -> b = vals[k]
            }
        }
        return Triple(r, if (gCount > 0) g / gCount else g, b)
    }

    private fun computeJpegRotation(chars: CameraCharacteristics, displayRotation: Int): Int {
        val sensorOrientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
        val isFront = chars.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_FRONT
        val deviceDegrees = when (displayRotation) {
            Surface.ROTATION_90 -> 90
            Surface.ROTATION_180 -> 180
            Surface.ROTATION_270 -> 270
            else -> 0
        }
        return if (isFront) {
            (sensorOrientation + deviceDegrees) % 360
        } else {
            (sensorOrientation - deviceDegrees + 360) % 360
        }
    }

    /**
     * Lê localização apenas se a permissão já estiver concedida (nunca solicita permissão nova).
     */
    @SuppressLint("MissingPermission")
    private fun getLastKnownLocationIfPermitted(context: Context): Triple<Double, Double, Double?>? {
        val hasFine = ContextCompat.checkSelfPermission(
            context, Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val hasCoarse = ContextCompat.checkSelfPermission(
            context, Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasFine && !hasCoarse) return null

        return runCatching {
            val lm = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
            val loc = (if (hasFine) lm.getLastKnownLocation(LocationManager.GPS_PROVIDER) else null)
                ?: lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)
                ?: return null
            val alt = if (loc.hasAltitude()) loc.altitude else null
            Triple(loc.latitude, loc.longitude, alt)
        }.getOrNull()
    }
}
