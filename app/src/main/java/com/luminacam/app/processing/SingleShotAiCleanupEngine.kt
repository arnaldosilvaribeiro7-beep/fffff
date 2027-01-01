package com.luminacam.app.processing

import android.content.Context
import android.graphics.Bitmap
import kotlinx.coroutines.ensureActive
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.coroutines.coroutineContext
import kotlin.math.max
import kotlin.math.roundToInt

data class SingleShotCleanupResult(
    val bitmap: Bitmap,
    val nativeWidth: Int,
    val nativeHeight: Int,
    val outputWidth: Int,
    val outputHeight: Int,
    val usedSuperResNeural: Boolean,
    val usedNafnetNeural: Boolean,
    val usedRefinement: Boolean,
    val statusNote: String,
    val summaryLabel: String
)

/**
 * Motor rápido de "Limpeza avançada" de CAPTURA ÚNICA (100% OpenCV nativo C++ / NEON).
 *
 * Projetado para finalizar em poucos segundos (~1–4 s em aparelhos intermediários como o
 * Motorola Moto G53 5G), sem modelos ONNX pesados (NAFNet / Real-ESRGAN CPU) e sem downloads.
 *
 * Etapas:
 * 1. Supressão vetorial de hot-pixels e impulsos cromáticos (mediana 3×3 seletiva em YCrCb)
 * 2. Redução de ruído preservando textura (luma bilateral leve + croma gaussiano forte)
 * 3. Microcontraste e clareza local sutil em CIE Lab (CLAHE conservador — pulado se HDR Scape ativo)
 * 4. Nitidez adaptativa protegida contra ruído e halos (unsharp mask em luminância com gate SNR)
 * 5. HDR Scape independente (se ativado pelo usuário)
 * 6. Exportação na resolução original exata ou ampliada (Lanczos-4 até 4608 px)
 */
object SingleShotAiCleanupEngine {

    private const val MAX_OUTPUT_DIM = 4608
    private const val FAST_UPSCALE_FACTOR = 1.5f

    suspend fun process(
        @Suppress("UNUSED_PARAMETER") context: Context,
        singleFrame: Bitmap,
        keepOriginalResolution: Boolean,
        applyHdrScape: Boolean,
        hdrScapeParams: HdrScapeParams,
        @Suppress("UNUSED_PARAMETER") autoDownloadAuthorized: Boolean = false,
        onProgress: (String) -> Unit = {}
    ): SingleShotCleanupResult {
        val nativeW = singleFrame.width
        val nativeH = singleFrame.height
        val stages = mutableListOf<String>()
        var usedRefinement = false

        var working: Bitmap = singleFrame.copy(Bitmap.Config.ARGB_8888, true)

        try {
            coroutineContext.ensureActive()

            val hasCv = OpenCvComputationalEngine.ensureInitialized()
            if (hasCv) {
                onProgress("Limpando ruído e pixels quentes...")
                val applied = applyFastCleanupOpenCv(
                    bitmap = working,
                    applySubtleMicroContrast = !applyHdrScape
                )
                if (applied) {
                    usedRefinement = true
                    stages.add("Limpeza rápida OpenCV")
                }
            } else {
                onProgress("Refinando nitidez e cores...")
                stages.add("Captura única")
            }

            coroutineContext.ensureActive()

            // HDR Scape permanece completamente separado/opcional.
            if (applyHdrScape) {
                onProgress("Aplicando HDR Scape...")
                if (SnapseedHdrEngine.applyInPlace(working, hdrScapeParams)) {
                    stages.add("HDR-Scape")
                }
            }

            coroutineContext.ensureActive()

            if (keepOriginalResolution) {
                if (working.width != nativeW || working.height != nativeH) {
                    val resized = resizeLanczos4Exact(working, nativeW, nativeH)
                    if (resized !== working && !working.isRecycled) working.recycle()
                    working = resized
                }
                stages.add("Resolução original")
            } else {
                onProgress("Ampliando com Lanczos-4...")
                val maxSide = max(working.width, working.height)
                val targetMax = (maxSide * FAST_UPSCALE_FACTOR)
                    .roundToInt()
                    .coerceIn(maxSide, MAX_OUTPUT_DIM)
                if (targetMax > maxSide + 16) {
                    val scale = targetMax.toFloat() / maxSide.toFloat()
                    val tw = (working.width * scale).roundToInt().coerceAtLeast(nativeW)
                    val th = (working.height * scale).roundToInt().coerceAtLeast(nativeH)
                    val upscaled = resizeLanczos4Exact(working, tw, th)
                    if (upscaled !== working && !working.isRecycled) working.recycle()
                    working = upscaled
                    // Micro-nitidez pós-ampliação muito sutil para manter bordas limpas
                    if (hasCv) applyFastAdaptiveSharpenOpenCv(working, amount = 0.28f)
                }
                stages.add("Resolução ampliada")
            }

            val summary = if (stages.isEmpty()) "Captura única" else stages.joinToString(" → ")
            return SingleShotCleanupResult(
                bitmap = working,
                nativeWidth = nativeW,
                nativeHeight = nativeH,
                outputWidth = working.width,
                outputHeight = working.height,
                usedSuperResNeural = false,
                usedNafnetNeural = false,
                usedRefinement = usedRefinement,
                statusNote = "Processamento óptico local rápido concluído sem modelos ONNX pesados.",
                summaryLabel = summary
            )
        } catch (t: Throwable) {
            if (t is kotlinx.coroutines.CancellationException) {
                if (!working.isRecycled) working.recycle()
                throw t
            }
            if (working.isRecycled) {
                working = singleFrame.copy(Bitmap.Config.ARGB_8888, true)
            }
            return SingleShotCleanupResult(
                bitmap = working,
                nativeWidth = nativeW,
                nativeHeight = nativeH,
                outputWidth = working.width,
                outputHeight = working.height,
                usedSuperResNeural = false,
                usedNafnetNeural = false,
                usedRefinement = usedRefinement,
                statusNote = "Recuperação segura: ${t.message ?: "falha interna"}",
                summaryLabel = "Recuperado"
            )
        }
    }

    /**
     * Pipeline OpenCV C++ vetorizado (executa rápido em ARM64):
     * 1. Remove hot-pixels brancos e picos de cor isolados comparando com mediana 3×3
     * 2. Limpeza forte de croma (Cr/Cb) e leve em luminância preservando bordas (bilateral)
     * 3. Microcontraste sutil via CLAHE em CIE Lab (quando HDR Scape está desligado)
     * 4. Nitidez adaptativa leve protegida contra amplificação de ruído
     */
    private fun applyFastCleanupOpenCv(
        bitmap: Bitmap,
        applySubtleMicroContrast: Boolean
    ): Boolean {
        val rgba = Mat()
        val rgb = Mat()
        val ycrcb = Mat()
        val ycrcbChannels = ArrayList<Mat>(3)

        return try {
            Utils.bitmapToMat(bitmap, rgba)
            Imgproc.cvtColor(rgba, rgb, Imgproc.COLOR_RGBA2RGB)
            Imgproc.cvtColor(rgb, ycrcb, Imgproc.COLOR_RGB2YCrCb)
            Core.split(ycrcb, ycrcbChannels)
            if (ycrcbChannels.size != 3) return false

            val y = ycrcbChannels[0]
            val cr = ycrcbChannels[1]
            val cb = ycrcbChannels[2]

            // Estima brilho médio rápido para calibrar força do denoise (mais forte em cenas escuras)
            val meanLuma = Core.mean(y).`val`[0].coerceIn(1.0, 255.0)
            val darkFactor = ((125.0 - meanLuma) / 95.0).coerceIn(0.0, 1.0)

            // 1. Correção rápida de hot-pixels isolados em Y e picos cromáticos em Cr/Cb
            val yMedian = Mat()
            val yDiff = Mat()
            val hotMask = Mat()
            Imgproc.medianBlur(y, yMedian, 3)
            Core.subtract(y, yMedian, yDiff)
            Imgproc.threshold(yDiff, hotMask, 46.0, 255.0, Imgproc.THRESH_BINARY)
            yMedian.copyTo(y, hotMask)
            hotMask.release()
            yDiff.release()
            yMedian.release()

            val crMedian = Mat()
            val cbMedian = Mat()
            Imgproc.medianBlur(cr, crMedian, 3)
            Imgproc.medianBlur(cb, cbMedian, 3)

            // 2. Denoise de croma limpo (remove manchas roxas/verdes sem tirar nitidez!)
            val crBlur = Mat()
            val cbBlur = Mat()
            val chromaKernel = if (darkFactor > 0.35) 5.0 else 3.0
            Imgproc.GaussianBlur(crMedian, crBlur, Size(chromaKernel, chromaKernel), 0.0)
            Imgproc.GaussianBlur(cbMedian, cbBlur, Size(chromaKernel, chromaKernel), 0.0)
            val chromaBlend = 0.55 + 0.25 * darkFactor
            Core.addWeighted(cr, 1.0 - chromaBlend, crBlur, chromaBlend, 0.0, cr)
            Core.addWeighted(cb, 1.0 - chromaBlend, cbBlur, chromaBlend, 0.0, cb)
            crMedian.release()
            cbMedian.release()
            crBlur.release()
            cbBlur.release()

            // Denoise de luminância rápido e preservador de bordas (bilateral curto em 1 passada)
            val yBilateral = Mat()
            val sigmaColor = 10.0 + darkFactor * 16.0
            val sigmaSpace = 4.0 + darkFactor * 2.0
            Imgproc.bilateralFilter(y, yBilateral, 5, sigmaColor, sigmaSpace)
            val lumaBlend = 0.24 + 0.26 * darkFactor
            Core.addWeighted(y, 1.0 - lumaBlend, yBilateral, lumaBlend, 0.0, y)
            yBilateral.release()

            // 3. Microcontraste local sutil em luminância (quando HDR Scape não está ativo)
            if (applySubtleMicroContrast) {
                val clahe = Imgproc.createCLAHE(1.45, Size(8.0, 8.0))
                val yClahe = Mat()
                clahe.apply(y, yClahe)
                // Mistura moderada para dar profundidade e clareza natural sem cara artificial
                Core.addWeighted(y, 0.68, yClahe, 0.32, 0.0, y)
                yClahe.release()
            }

            // 4. Nitidez adaptativa seletiva no canal Y (evita halos e não reforça ruído)
            applyFastSharpenToChannel(y, amount = 0.42 + 0.08 * (1.0 - darkFactor))

            // Reconverte para ARGB_8888
            val merged = Mat()
            val outRgb = Mat()
            Core.merge(ycrcbChannels, merged)
            Imgproc.cvtColor(merged, outRgb, Imgproc.COLOR_YCrCb2RGB)
            Imgproc.cvtColor(outRgb, rgba, Imgproc.COLOR_RGB2RGBA)
            Utils.matToBitmap(rgba, bitmap)
            merged.release()
            outRgb.release()
            true
        } catch (_: Throwable) {
            false
        } finally {
            runCatching { rgba.release() }
            runCatching { rgb.release() }
            runCatching { ycrcb.release() }
            ycrcbChannels.forEach { runCatching { it.release() } }
        }
    }

    private fun applyFastSharpenToChannel(y: Mat, amount: Double) {
        val blur = Mat()
        val y16 = Mat()
        val blur16 = Mat()
        val diff = Mat()
        val absDiff = Mat()
        val mask = Mat()
        val boosted = Mat()
        val out16 = Mat()
        try {
            Imgproc.GaussianBlur(y, blur, Size(0.0, 0.0), 1.15)
            y.convertTo(y16, CvType.CV_16S)
            blur.convertTo(blur16, CvType.CV_16S)
            Core.subtract(y16, blur16, diff)
            Core.convertScaleAbs(diff, absDiff)
            // Gate de ruído: só realça detalhes acima de 3 níveis de luminância
            Imgproc.threshold(absDiff, mask, 3.0, 255.0, Imgproc.THRESH_BINARY)
            diff.convertTo(boosted, CvType.CV_16S, amount)
            Core.add(y16, boosted, out16)
            val sharp8 = Mat()
            out16.convertTo(sharp8, CvType.CV_8U)
            sharp8.copyTo(y, mask)
            sharp8.release()
        } finally {
            runCatching { blur.release() }
            runCatching { y16.release() }
            runCatching { blur16.release() }
            runCatching { diff.release() }
            runCatching { absDiff.release() }
            runCatching { mask.release() }
            runCatching { boosted.release() }
            runCatching { out16.release() }
        }
    }

    private fun applyFastAdaptiveSharpenOpenCv(bitmap: Bitmap, amount: Float) {
        val rgba = Mat()
        val rgb = Mat()
        val ycrcb = Mat()
        val channels = ArrayList<Mat>(3)
        val merged = Mat()
        val outRgb = Mat()
        try {
            Utils.bitmapToMat(bitmap, rgba)
            Imgproc.cvtColor(rgba, rgb, Imgproc.COLOR_RGBA2RGB)
            Imgproc.cvtColor(rgb, ycrcb, Imgproc.COLOR_RGB2YCrCb)
            Core.split(ycrcb, channels)
            if (channels.size == 3) {
                applyFastSharpenToChannel(channels[0], amount.toDouble())
                Core.merge(channels, merged)
                Imgproc.cvtColor(merged, outRgb, Imgproc.COLOR_YCrCb2RGB)
                Imgproc.cvtColor(outRgb, rgba, Imgproc.COLOR_RGB2RGBA)
                Utils.matToBitmap(rgba, bitmap)
            }
        } catch (_: Throwable) {
            // Ignora falha silenciosamente mantendo bitmap válido
        } finally {
            runCatching { rgba.release() }
            runCatching { rgb.release() }
            runCatching { ycrcb.release() }
            channels.forEach { runCatching { it.release() } }
            runCatching { merged.release() }
            runCatching { outRgb.release() }
        }
    }

    private fun resizeLanczos4Exact(source: Bitmap, targetW: Int, targetH: Int): Bitmap {
        if (source.width == targetW && source.height == targetH) return source
        if (OpenCvComputationalEngine.ensureInitialized()) {
            val srcMat = Mat()
            val dstMat = Mat()
            val out = try {
                Utils.bitmapToMat(source, srcMat)
                Imgproc.resize(
                    srcMat,
                    dstMat,
                    Size(targetW.toDouble(), targetH.toDouble()),
                    0.0,
                    0.0,
                    Imgproc.INTER_LANCZOS4
                )
                Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888).also {
                    Utils.matToBitmap(dstMat, it)
                }
            } catch (_: Throwable) {
                null
            } finally {
                runCatching { srcMat.release() }
                runCatching { dstMat.release() }
            }
            if (out != null) return out
        }
        return Bitmap.createScaledBitmap(source, targetW, targetH, true)
    }
}
