package com.luminacam.app.camera

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.BlackLevelPattern
import android.hardware.camera2.params.RggbChannelVector
import android.media.Image
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import com.luminacam.app.processing.OpenCvComputationalEngine
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Size as CvSize
import org.opencv.imgproc.Imgproc
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

data class RawSupportInfo(
    val cameraId: String?,
    val isSupported: Boolean,
    val width: Int = 0,
    val height: Int = 0,
    val cfaPattern: Int = CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_RGGB,
    val statusLabel: String
)

data class SmartRawExifMeta(
    val make: String = android.os.Build.MANUFACTURER,
    val model: String = android.os.Build.MODEL,
    val iso: Int? = null,
    val exposureTimeNs: Long? = null,
    val aperture: Float? = null,
    val focalLengthMm: Float? = null,
    val exposureModeLabel: String = "AUTO"
)

data class SmartRawCaptureResult(
    val bitmap: Bitmap,
    val framesCaptured: Int,
    val framesFused: Int,
    val usedTrueRawSensor: Boolean,
    val usedFullResBayer: Boolean,
    val exifMeta: SmartRawExifMeta,
    val pathNote: String
)

/**
 * Motor de Captura Inteligente RAW Multi-Quadro (Camera2 RAW_SENSOR + ImageReader),
 * inspirado nos princípios do Google HDR+:
 *
 * - Streaming sequencial em memória constante (ideal para 4 GB RAM, SEM depender de largeHeap).
 * - NUNCA mantém todos os quadros RAW simultaneamente na memória.
 * - Alinhamento sub-quadro par (preserva fase Bayer R/Gr/Gb/B) via phaseCorrelate OpenCV.
 * - Rejeição adaptativa de quadros tremidos e anti-ghosting contínuo por pixel baseado no ruído.
 * - Fusão diretamente no domínio linear Bayer ANTES do demosaicing.
 * - NUNCA salva arquivos intermediários na galeria e fecha todos os Image/buffers imediatamente.
 * - Se o sensor não suportar RAW_SENSOR real, retorna null com diagnóstico honesto (sem simular RAW).
 */
object SmartRawCaptureEngine {

    private const val MAX_FULL_BAYER_PIXELS = 16_000_000L
    private const val MIN_FREE_RAM_FOR_FULL_BAYER_MB = 650L
    private const val MIN_FREE_RAM_FOR_MULTI_FRAME_MB = 300L

    fun inspectRawSupport(context: Context, isFront: Boolean): RawSupportInfo {
        return runCatching {
            val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val targetFacing = if (isFront) {
                CameraCharacteristics.LENS_FACING_FRONT
            } else {
                CameraCharacteristics.LENS_FACING_BACK
            }
            val camId = manager.cameraIdList.firstOrNull { id ->
                manager.getCameraCharacteristics(id)
                    .get(CameraCharacteristics.LENS_FACING) == targetFacing
            } ?: return RawSupportInfo(
                cameraId = null,
                isSupported = false,
                statusLabel = "Câmera não encontrada"
            )

            val chars = manager.getCameraCharacteristics(camId)
            val caps = chars.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: IntArray(0)
            val hasRawCap = caps.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_RAW)
            val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            val rawSizes = map?.getOutputSizes(ImageFormat.RAW_SENSOR)
            val bestSize = rawSizes?.maxByOrNull { it.width.toLong() * it.height.toLong() }
            val cfa = chars.get(CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT)
                ?: CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_RGGB

            if (hasRawCap && bestSize != null) {
                RawSupportInfo(
                    cameraId = camId,
                    isSupported = true,
                    width = bestSize.width,
                    height = bestSize.height,
                    cfaPattern = cfa,
                    statusLabel = "RAW_SENSOR real (${bestSize.width}×${bestSize.height})"
                )
            } else {
                RawSupportInfo(
                    cameraId = camId,
                    isSupported = false,
                    statusLabel = "RAW_SENSOR indisponível neste sensor (usará fallback multi-quadro)"
                )
            }
        }.getOrElse {
            RawSupportInfo(
                cameraId = null,
                isSupported = false,
                statusLabel = "Falha ao inspecionar suporte RAW"
            )
        }
    }

    /**
     * Decide quantidade adaptativa de quadros conforme iluminação, estabilidade e RAM livre.
     */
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
            freeMb < 500L -> 3
            freeMb < 750L -> 4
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
    ): SmartRawCaptureResult? = withContext(Dispatchers.Default) {
        val support = inspectRawSupport(context, isFrontCamera)
        val camId = support.cameraId
        if (!support.isSupported || camId == null) {
            return@withContext null
        }

        val hasCv = OpenCvComputationalEngine.ensureInitialized()
        if (!hasCv) return@withContext null

        val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val chars = runCatching { manager.getCameraCharacteristics(camId) }.getOrNull()
            ?: return@withContext null
        val whiteLevel = (chars.get(CameraCharacteristics.SENSOR_INFO_WHITE_LEVEL) ?: 1023)
            .coerceAtLeast(255)
        val defaultBlack = chars.get(CameraCharacteristics.SENSOR_BLACK_LEVEL_PATTERN)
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
        // maxImages = 2 para evitar retenção excessiva de buffers RAW na RAM
        val reader = ImageReader.newInstance(support.width, support.height, ImageFormat.RAW_SENSOR, 2)

        var cameraDevice: CameraDevice? = null
        var captureSession: CameraCaptureSession? = null

        // Acumuladores streaming alocados apenas quando o frame 0 chegar
        var bayerSum: IntArray? = null
        var bayerWeight: ShortArray? = null
        var superR: FloatArray? = null
        var superG: FloatArray? = null
        var superB: FloatArray? = null
        var superW: FloatArray? = null
        var refProxy: FloatArray? = null
        var refProxyMat: Mat? = null
        var refSharpness = 0.0
        var refNoiseSigma = 0.012f
        var proxyW = 0
        var proxyH = 0
        var rawW = support.width
        var rawH = support.height
        var halfW = rawW / 2
        var halfH = rawH / 2
        var framesCaptured = 0
        var framesFused = 0
        var refResult: TotalCaptureResult? = null
        var lockedIso: Int? = null
        var lockedShutterNs: Long? = null

        try {
            onProgress("Abrindo sensor RAW...")
            val deviceDeferred = CompletableDeferred<CameraDevice?>()
            manager.openCamera(camId, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    deviceDeferred.complete(camera)
                }

                override fun onDisconnected(camera: CameraDevice) {
                    camera.close()
                    if (!deviceDeferred.isCompleted) deviceDeferred.complete(null)
                }

                override fun onError(camera: CameraDevice, error: Int) {
                    camera.close()
                    if (!deviceDeferred.isCompleted) deviceDeferred.complete(null)
                }
            }, handler)

            cameraDevice = withTimeoutOrNull(4500L) { deviceDeferred.await() }
                ?: return@withContext null

            val sessionDeferred = CompletableDeferred<CameraCaptureSession?>()
            @Suppress("DEPRECATION")
            cameraDevice.createCaptureSession(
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
                ?: return@withContext null

            // 1. Warmup AE/AF rápido (quadros descartados imediatamente) para fixar exposição coerente
            val useManual = manualSettings.isManualExposure &&
                sensorCaps?.isoRange != null &&
                sensorCaps.exposureTimeRangeNs != null

            if (useManual) {
                lockedIso = manualSettings.requestedIso
                lockedShutterNs = manualSettings.requestedShutterNsFor(sensorCaps)
            } else {
                val warmupReady = CompletableDeferred<TotalCaptureResult?>()
                reader.setOnImageAvailableListener({ r ->
                    runCatching { r.acquireLatestImage()?.close() }
                }, handler)
                val warmupReq = cameraDevice.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                    addTarget(reader.surface)
                    set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                    set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                    set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                }.build()
                var warmupFrames = 0
                captureSession.setRepeatingRequest(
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
                                warmupFrames >= 8
                            if (converged && !warmupReady.isCompleted) {
                                warmupReady.complete(result)
                            }
                        }
                    },
                    handler
                )
                val wRes = withTimeoutOrNull(950L) { warmupReady.await() }
                runCatching { captureSession?.stopRepeating() }
                lockedIso = wRes?.get(CaptureResult.SENSOR_SENSITIVITY)
                lockedShutterNs = wRes?.get(CaptureResult.SENSOR_EXPOSURE_TIME)
            }

            // 2. Aquisição e fusão STREAMING (um quadro RAW por vez!)
            for (idx in 0 until targetFrames) {
                onProgress("RAW inteligente ${idx + 1}/$targetFrames...")
                val imgDef = CompletableDeferred<Image?>()
                val resDef = CompletableDeferred<TotalCaptureResult?>()

                reader.setOnImageAvailableListener({ r ->
                    val im = runCatching { r.acquireLatestImage() }.getOrNull()
                    if (!imgDef.isCompleted) imgDef.complete(im) else im?.close()
                }, handler)

                val reqBuilder = cameraDevice.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                    addTarget(reader.surface)
                    set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                    set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                    set(CaptureRequest.STATISTICS_LENS_SHADING_MAP_MODE, CaptureRequest.STATISTICS_LENS_SHADING_MAP_MODE_ON)
                    // Mantém a mesma exposição durante todo o burst para alinhamento linear perfeito
                    if (lockedIso != null && lockedShutterNs != null) {
                        set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
                        set(CaptureRequest.SENSOR_SENSITIVITY, lockedIso)
                        set(CaptureRequest.SENSOR_EXPOSURE_TIME, lockedShutterNs)
                        set(CaptureRequest.SENSOR_FRAME_DURATION, max(lockedShutterNs!!, 33_333_333L))
                    } else {
                        set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                        set(CaptureRequest.CONTROL_AE_LOCK, idx > 0)
                    }
                }

                captureSession.capture(
                    reqBuilder.build(),
                    object : CameraCaptureSession.CaptureCallback() {
                        override fun onCaptureCompleted(
                            session: CameraCaptureSession,
                            request: CaptureRequest,
                            result: TotalCaptureResult
                        ) {
                            if (!resDef.isCompleted) resDef.complete(result)
                        }
                    },
                    handler
                )

                val img = withTimeoutOrNull(5000L) { imgDef.await() }
                val res = withTimeoutOrNull(5000L) { resDef.await() }

                if (img == null) {
                    continue
                }

                // Fecha SEMPRE o Image imediatamente após incorporar os dados no acumulador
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
                    val whiteMinusBlack = (whiteLevel - blackLevels.average().toFloat()).coerceAtLeast(128f)
                    val cfaOffsets = cfaChannelOffsets(support.cfaPattern)

                    // Constrói proxy leve (subamostrado) para nitidez, ruído e alinhamento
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
                        buf.asShortBuffer().get(shortRow, 0, min(rowStrideShorts, buf.remaining() / 2))
                        var px = 0
                        val pBase = py * pW
                        while (px < pW) {
                            val xEven = (px * step * 2).coerceAtMost(rawW - 2)
                            val rawIdx = xEven * pixelStrideShorts
                            val v = if (rawIdx < shortRow.size) (shortRow[rawIdx].toInt() and 0xFFFF) else 0
                            val norm = ((v - blackLevels[0]) / whiteMinusBlack).coerceIn(0f, 1f)
                            proxy[pBase + px] = norm
                            sumProxy += norm
                            px++
                        }
                        py++
                    }

                    val frameSharp = computeProxySharpness(proxy, pW, pH)

                    if (framesFused == 0) {
                        refResult = res
                        proxyW = pW
                        proxyH = pH
                        refProxy = proxy
                        refProxyMat = floatArrayToMat(proxy, pW, pH)
                        refSharpness = frameSharp
                        refNoiseSigma = estimateProxyNoiseSigma(proxy, pW, pH, (sumProxy / proxy.size).toFloat())

                        if (useFullBayer) {
                            val bSum = IntArray(rawW * rawH)
                            val bWgt = ShortArray(rawW * rawH)
                            val rowShorts = ShortArray(rowStrideShorts)
                            val refW = 10 // peso base inteiro 10 (escala 0..10 para máxima precisão em Int)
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
                                    val clean = (rawVal - bl).coerceIn(0f, whiteLevel.toFloat()).roundToInt()
                                    bSum[base + x] = clean * refW
                                    bWgt[base + x] = refW.toShort()
                                }
                            }
                            bayerSum = bSum
                            bayerWeight = bWgt
                        } else {
                            // Modo ultra-leve (superpixel 2×2): reduz uso de RAM em ~4× mantendo linearidade RAW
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
                        // Descarta automaticamente quadros claramente borrados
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
                            // Movimento excessivo da mão/cena: ignora este quadro para evitar fantasmas
                            return@use
                        }

                        // Converte deslocamento do proxy para deslocamento PAR em pixels Bayer
                        val dxRaw = ((shift.first * step * 2.0) / 2.0).roundToInt() * 2
                        val dyRaw = ((shift.second * step * 2.0) / 2.0).roundToInt() * 2
                        val noiseThreshold = (refNoiseSigma * whiteMinusBlack * 2.6f).coerceAtLeast(18f)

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
                                    val clean = (rawVal - bl).coerceIn(0f, whiteLevel.toFloat()).roundToInt()
                                    val refEst = curBayerSum[base + x] / max(curBayerWeight[base + x].toInt(), 1)
                                    val diff = (clean - refEst).toFloat()
                                    // Anti-ghosting contínuo inspirado no HDR+
                                    val gW = exp(-(diff * diff) * inv2Sig2)
                                    val iW = (gW * 10f).roundToInt().coerceIn(0, 10)
                                    if (iW > 0) {
                                        curBayerSum[base + x] += clean * iW
                                        curBayerWeight[base + x] = (curBayerWeight[base + x] + iW).coerceAtMost(32000).toShort()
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
            }

            // Libera imediatamente proxies e recursos Camera2 antes do demosaicing
            runCatching { refProxyMat?.release() }
            refProxyMat = null
            refProxy = null
            runCatching { captureSession?.close() }
            captureSession = null
            runCatching { cameraDevice?.close() }
            cameraDevice = null
            runCatching { reader.close() }

            if (framesFused == 0) return@withContext null

            onProgress("Desenvolvendo RAW linear ($framesFused quadros)...")
            val wbGains = readWhiteBalanceGains(refResult)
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
                    whiteLevel = whiteLevel,
                    cfaPattern = support.cfaPattern,
                    wbGains = wbGains,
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
                    orientationDeg = orientationDeg,
                    mirrorHorizontal = isFrontCamera
                )
            } else {
                null
            }) ?: return@withContext null

            val exif = SmartRawExifMeta(
                iso = refResult?.get(CaptureResult.SENSOR_SENSITIVITY) ?: lockedIso,
                exposureTimeNs = refResult?.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: lockedShutterNs,
                aperture = refResult?.get(CaptureResult.LENS_APERTURE),
                focalLengthMm = refResult?.get(CaptureResult.LENS_FOCAL_LENGTH),
                exposureModeLabel = if (useManual) "MANUAL" else "AUTO"
            )

            return@withContext SmartRawCaptureResult(
                bitmap = developedBitmap,
                framesCaptured = framesCaptured,
                framesFused = framesFused,
                usedTrueRawSensor = true,
                usedFullResBayer = useFullBayer,
                exifMeta = exif,
                pathNote = if (useFullBayer) {
                    "RAW_SENSOR Bayer ($framesFused/$framesCaptured quadros fundidos)"
                } else {
                    "RAW_SENSOR superpixel econômico ($framesFused/$framesCaptured quadros)"
                }
            )
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { refProxyMat?.release() }
            runCatching { captureSession?.close() }
            runCatching { cameraDevice?.close() }
            runCatching { reader.close() }
            runCatching { thread.quitSafely() }
        }
    }

    private fun developFullBayer(
        bayerSum: IntArray,
        bayerWeight: ShortArray,
        width: Int,
        height: Int,
        whiteLevel: Int,
        cfaPattern: Int,
        wbGains: FloatArray,
        orientationDeg: Int,
        mirrorHorizontal: Boolean
    ): Bitmap? {
        val bayer16 = Mat(height, width, CvType.CV_16UC1)
        val rgb16 = Mat()
        val rgb32 = Mat()
        val srgb8 = Mat()
        val rgba8 = Mat()
        return try {
            val scaleTo16 = 65535.0f / whiteLevel.coerceAtLeast(255).toFloat()
            val outShorts = ShortArray(width * height)
            for (i in outShorts.indices) {
                val w = max(bayerWeight[i].toInt(), 1)
                val v = ((bayerSum[i].toFloat() / w) * scaleTo16).roundToInt().coerceIn(0, 65535)
                outShorts[i] = v.toShort()
            }
            bayer16.put(0, 0, outShorts)

            // Edge-aware demosaicing em C++ OpenCV (zero artefatos de zíper)
            val bayerCode = when (cfaPattern) {
                CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_GRBG -> Imgproc.COLOR_BayerGR2RGB_EA
                CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_GBRG -> Imgproc.COLOR_BayerGB2RGB_EA
                CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_BGGR -> Imgproc.COLOR_BayerBG2RGB_EA
                else -> Imgproc.COLOR_BayerRG2RGB_EA
            }
            Imgproc.cvtColor(bayer16, rgb16, bayerCode)
            bayer16.release()

            rgb16.convertTo(rgb32, CvType.CV_32FC3, 1.0 / 65535.0)
            rgb16.release()

            applyLinearWbAndFilmicTone(rgb32, wbGains)
            rgb32.convertTo(srgb8, CvType.CV_8UC3, 255.0)
            rgb32.release()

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

    private fun developSuperpixelRgb(
        sumR: FloatArray,
        sumG: FloatArray,
        sumB: FloatArray,
        sumW: FloatArray,
        width: Int,
        height: Int,
        wbGains: FloatArray,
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
            applyLinearWbAndFilmicTone(rgb32, wbGains)
            rgb32.convertTo(srgb8, CvType.CV_8UC3, 255.0)
            rgb32.release()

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
     * Balanço de branco linear + curva tonal fílmica suave (sombra limpa, roll-off natural
     * nas altas luzes e codificação gama sRGB) — ideal como base para edição posterior.
     */
    private fun applyLinearWbAndFilmicTone(rgb32: Mat, wbGains: FloatArray) {
        val rGain = wbGains[0].coerceIn(0.65f, 3.0f)
        val gGain = wbGains[1].coerceIn(0.65f, 2.0f)
        val bGain = wbGains[2].coerceIn(0.65f, 3.0f)
        val minG = min(rGain, min(gGain, bGain)).coerceAtLeast(0.1f)
        val nr = rGain / minG
        val ng = gGain / minG
        val nb = bGain / minG

        val rows = rgb32.rows()
        val cols = rgb32.cols()
        val rowBuf = FloatArray(cols * 3)
        // Normalização de exposição linear leve para não deixar RAW escuro
        var sampleSum = 0.0
        var sampleCount = 0
        val sampleStep = max(rows / 32, 1)
        for (y in 0 until rows step sampleStep) {
            rgb32.get(y, 0, rowBuf)
            for (x in 0 until cols step max(cols / 32, 1)) {
                val base = x * 3
                val lum = 0.2126 * rowBuf[base] * nr + 0.7152 * rowBuf[base + 1] * ng + 0.0722 * rowBuf[base + 2] * nb
                sampleSum += lum
                sampleCount++
            }
        }
        val meanLum = (sampleSum / max(sampleCount, 1)).toFloat().coerceIn(0.02f, 0.75f)
        val autoGain = (0.20f / meanLum).coerceIn(0.75f, 2.8f)

        val invGamma = 1.0f / 2.2f
        for (y in 0 until rows) {
            rgb32.get(y, 0, rowBuf)
            for (x in 0 until cols) {
                val base = x * 3
                var r = (rowBuf[base] * nr * autoGain).coerceAtLeast(0f)
                var g = (rowBuf[base + 1] * ng * autoGain).coerceAtLeast(0f)
                var b = (rowBuf[base + 2] * nb * autoGain).coerceAtLeast(0f)
                // Roll-off suave Reinhard (evita estourar nuvens/céu em RAW linear)
                r = r / (1.0f + r * 0.35f)
                g = g / (1.0f + g * 0.35f)
                b = b / (1.0f + b * 0.35f)
                // Codificação sRGB com proteção suave perto de zero
                rowBuf[base] = encodeSrgb(r, invGamma)
                rowBuf[base + 1] = encodeSrgb(g, invGamma)
                rowBuf[base + 2] = encodeSrgb(b, invGamma)
            }
            rgb32.put(y, 0, rowBuf)
        }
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
        // Retorna índices (0=R, 1=G, 2=B) para posições [v00, v01, v10, v11]
        return when (cfaPattern) {
            CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_GRBG -> intArrayOf(1, 0, 2, 1)
            CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_GBRG -> intArrayOf(1, 2, 0, 1)
            CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_BGGR -> intArrayOf(2, 1, 1, 0)
            else -> intArrayOf(0, 1, 1, 2) // RGGB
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
}
