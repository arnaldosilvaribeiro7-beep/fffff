package com.luminacam.app.processing

import android.graphics.Bitmap
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

data class SignalCaptureHints(
    val iso: Int? = null,
    val exposureTimeNs: Long? = null,
    val alreadyMultiFrameFused: Boolean = false
)

/**
 * Motor determinístico de processamento de sinal fotográfico (100% OpenCV C++ local):
 *
 * Projetado para reduzir ruído de luminância/crominância, pontos brancos/escuros isolados
 * e serrilhado em diagonais/fios/cabelos SEM inventar textura artificial nem criar halos.
 *
 * Princípios:
 * - Opera na resolução nativa (zero redimensionamento oculto).
 * - Usa ISO/tempo de exposição reais quando disponíveis + medição de ruído MAD na cena.
 * - Corrige pixels quentes, mortos e impulsos cromáticos antes de filtrar.
 * - Separa croma (bilateral guiado por luminância) e luminância (bilateral calibrado por variância).
 * - Aplica nitidez com curva suave (soft-knee coring), nunca máscara binária dura.
 */
object PhotographicSignalProcessor {

    /**
     * Pipeline completo de limpeza de ruído, pixels defeituosos e redução de serrilhado.
     * Retorna true se aplicou com sucesso em resolução nativa.
     */
    fun denoiseAndSuppressDefects(
        bitmap: Bitmap,
        hints: SignalCaptureHints = SignalCaptureHints(),
        applySharpen: Boolean = false,
        sharpenStrength: Float = 0.24f
    ): Boolean {
        if (!OpenCvComputationalEngine.ensureInitialized()) return false
        if (bitmap.width < 32 || bitmap.height < 32) return false

        val rgba = Mat()
        val rgb = Mat()
        val ycrcb = Mat()
        val channels = ArrayList<Mat>(3)

        return try {
            Utils.bitmapToMat(bitmap, rgba)
            Imgproc.cvtColor(rgba, rgb, Imgproc.COLOR_RGBA2RGB)
            Imgproc.cvtColor(rgb, ycrcb, Imgproc.COLOR_RGB2YCrCb)
            rgb.release()
            Core.split(ycrcb, channels)
            if (channels.size != 3) return false

            val y = channels[0]
            val cr = channels[1]
            val cb = channels[2]

            val stats = estimateLumaAndNoise(y)
            val isoNorm = computeIsoFactor(hints.iso, stats.meanLuma)
            val darkFactor = ((105f - stats.meanLuma) / 80f).coerceIn(0f, 1f)
            val noiseLevel = (stats.noiseSigma * (0.65f + 0.55f * isoNorm)).coerceIn(0.6f, 12.0f)

            // 1. Correção de pixels brancos quentes, pixels escuros mortos e impulsos cromáticos isolados
            suppressIsolatedImpulsePixels(y, threshold = (28.0 + noiseLevel * 1.4).coerceIn(28.0, 52.0))
            suppressChromaImpulses(cr, threshold = 11.0)
            suppressChromaImpulses(cb, threshold = 11.0)

            // 2. Redução de ruído cromático guiada por bordas (remove manchas coloridas e false color
            //    de demosaicing sem borrar cor através de bordas finas)
            val chromaFactor = if (hints.alreadyMultiFrameFused) {
                (0.45f + 0.25f * isoNorm).coerceIn(0.35f, 0.72f)
            } else {
                (0.62f + 0.30f * max(isoNorm, darkFactor)).coerceIn(0.55f, 0.92f)
            }
            denoiseChromaEdgeAware(cr, strength = chromaFactor, isDark = darkFactor > 0.35f)
            denoiseChromaEdgeAware(cb, strength = chromaFactor, isDark = darkFactor > 0.35f)

            // 3. Redução de ruído de luminância adaptativa preservadora de bordas/texturas
            //    (pula filtragem pesada se já foi fundido em múltiplos quadros RAW)
            if (!hints.alreadyMultiFrameFused || isoNorm > 0.55f || noiseLevel > 2.2f) {
                val baseBlend = if (hints.alreadyMultiFrameFused) {
                    (0.10f + 0.16f * isoNorm).coerceIn(0.08f, 0.28f)
                } else {
                    (0.22f + 0.34f * max(isoNorm, darkFactor)).coerceIn(0.18f, 0.58f)
                }
                denoiseLumaAdaptive(
                    y = y,
                    noiseSigma = noiseLevel,
                    darkFactor = darkFactor,
                    maxBlend = baseBlend
                )
            }

            // 4. Nitidez conservadora anti-serrilhado com rampa suave (zero máscara binária, zero halos)
            if (applySharpen && sharpenStrength > 0.02f) {
                applySoftKneeAntiAliasedSharpen(
                    y = y,
                    noiseSigma = noiseLevel,
                    strength = sharpenStrength.coerceIn(0f, 0.55f)
                )
            }

            val merged = Mat()
            val outRgb = Mat()
            Core.merge(channels, merged)
            Imgproc.cvtColor(merged, outRgb, Imgproc.COLOR_YCrCb2RGB)
            merged.release()
            Imgproc.cvtColor(outRgb, rgba, Imgproc.COLOR_RGB2RGBA)
            outRgb.release()
            Utils.matToBitmap(rgba, bitmap)
            true
        } catch (_: Throwable) {
            false
        } finally {
            runCatching { rgba.release() }
            runCatching { rgb.release() }
            runCatching { ycrcb.release() }
            channels.forEach { runCatching { it.release() } }
        }
    }

    /**
     * Limpeza rápida de ruído cromático/zipper diretamente em um Mat RGB linear/sRGB de RAW.
     * Usada logo após demosaicing Bayer para remover moiré cromático e halos coloridos.
     */
    fun suppressDemosaicChromaArtifactsInRgb8(rgb8: Mat, iso: Int?) {
        if (rgb8.empty()) return
        val ycrcb = Mat()
        val channels = ArrayList<Mat>(3)
        val merged = Mat()
        try {
            Imgproc.cvtColor(rgb8, ycrcb, Imgproc.COLOR_RGB2YCrCb)
            Core.split(ycrcb, channels)
            if (channels.size != 3) return
            val isoBoost = computeIsoFactor(iso, Core.mean(channels[0]).`val`[0].toFloat())
            suppressChromaImpulses(channels[1], threshold = 8.0)
            suppressChromaImpulses(channels[2], threshold = 8.0)
            denoiseChromaEdgeAware(
                channels[1],
                strength = (0.55f + 0.30f * isoBoost).coerceIn(0.45f, 0.85f),
                isDark = isoBoost > 0.45f
            )
            denoiseChromaEdgeAware(
                channels[2],
                strength = (0.55f + 0.30f * isoBoost).coerceIn(0.45f, 0.85f),
                isDark = isoBoost > 0.45f
            )
            Core.merge(channels, merged)
            Imgproc.cvtColor(merged, rgb8, Imgproc.COLOR_YCrCb2RGB)
        } finally {
            runCatching { ycrcb.release() }
            runCatching { merged.release() }
            channels.forEach { runCatching { it.release() } }
        }
    }

    /**
     * Remove pixels quentes (brancos) E pixels mortos/frios (escuros) isolados comparando
     * com a mediana 3×3 local — nunca borra bordas contínuas, cabelos ou fios.
     */
    private fun suppressIsolatedImpulsePixels(channel: Mat, threshold: Double) {
        val median = Mat()
        val diffPos = Mat()
        val diffNeg = Mat()
        val hotMask = Mat()
        val coldMask = Mat()
        val unionMask = Mat()
        try {
            Imgproc.medianBlur(channel, median, 3)
            Core.subtract(channel, median, diffPos)
            Core.subtract(median, channel, diffNeg)
            Imgproc.threshold(diffPos, hotMask, threshold, 255.0, Imgproc.THRESH_BINARY)
            Imgproc.threshold(diffNeg, coldMask, threshold, 255.0, Imgproc.THRESH_BINARY)
            Core.bitwise_or(hotMask, coldMask, unionMask)
            median.copyTo(channel, unionMask)
        } finally {
            runCatching { median.release() }
            runCatching { diffPos.release() }
            runCatching { diffNeg.release() }
            runCatching { hotMask.release() }
            runCatching { coldMask.release() }
            runCatching { unionMask.release() }
        }
    }

    private fun suppressChromaImpulses(chroma: Mat, threshold: Double) {
        val median = Mat()
        val diff = Mat()
        val mask = Mat()
        try {
            Imgproc.medianBlur(chroma, median, 3)
            Core.absdiff(chroma, median, diff)
            Imgproc.threshold(diff, mask, threshold, 255.0, Imgproc.THRESH_BINARY)
            median.copyTo(chroma, mask)
        } finally {
            runCatching { median.release() }
            runCatching { diff.release() }
            runCatching { mask.release() }
        }
    }

    /**
     * Filtragem cromática preservadora de bordas: reduz manchas roxas/verdes e ruído de cor
     * em sombras sem vazar cor sobre fios, contornos ou objetos finos.
     */
    private fun denoiseChromaEdgeAware(chroma: Mat, strength: Float, isDark: Boolean) {
        val filtered = Mat()
        try {
            val diameter = if (isDark) 7 else 5
            val sigmaColor = 10.0 + strength * 16.0
            val sigmaSpace = 4.0 + strength * 4.5
            Imgproc.bilateralFilter(chroma, filtered, diameter, sigmaColor, sigmaSpace)
            val blend = strength.toDouble().coerceIn(0.25, 0.90)
            Core.addWeighted(chroma, 1.0 - blend, filtered, blend, 0.0, chroma)
        } finally {
            runCatching { filtered.release() }
        }
    }

    /**
     * Denoise de luminância ponderado por variância local:
     * - Áreas lisas/sombras (baixa variância) recebem limpeza mais firme.
     * - Cabelos, tecidos, folhas, madeira e bordas (alta variância) preservam a captura nativa.
     */
    private fun denoiseLumaAdaptive(
        y: Mat,
        noiseSigma: Float,
        darkFactor: Float,
        maxBlend: Float
    ) {
        val y32 = Mat()
        val ySmooth = Mat()
        val smooth32 = Mat()
        val meanLocal = Mat()
        val sqLocal = Mat()
        val meanSq = Mat()
        val variance = Mat()
        val tmp = Mat()

        try {
            val sigmaColor = (6.5 + noiseSigma * 2.4 + darkFactor * 6.0).coerceIn(6.5, 24.0)
            val sigmaSpace = (3.0 + darkFactor * 2.0).coerceIn(3.0, 5.5)
            Imgproc.bilateralFilter(y, ySmooth, 5, sigmaColor, sigmaSpace)

            y.convertTo(y32, CvType.CV_32F)
            ySmooth.convertTo(smooth32, CvType.CV_32F)

            // Calcula mapa de variância local 5×5 (textura vs área lisa)
            Imgproc.boxFilter(y32, meanLocal, CvType.CV_32F, Size(5.0, 5.0))
            Core.multiply(y32, y32, sqLocal)
            Imgproc.boxFilter(sqLocal, meanSq, CvType.CV_32F, Size(5.0, 5.0))
            Core.multiply(meanLocal, meanLocal, tmp)
            Core.subtract(meanSq, tmp, variance)

            val noiseVarThresh = (noiseSigma * noiseSigma * 6.5f).coerceIn(18f, 380f)
            val rows = y.rows()
            val cols = y.cols()
            val rOrig = FloatArray(cols)
            val rSmooth = FloatArray(cols)
            val rVar = FloatArray(cols)

            for (row in 0 until rows) {
                y32.get(row, 0, rOrig)
                smooth32.get(row, 0, rSmooth)
                variance.get(row, 0, rVar)
                for (col in 0 until cols) {
                    val v = max(rVar[col], 0f)
                    // Peso cai rapidamente em texturas reais/bordas finas (preserva fios e tecidos)
                    val flatness = (1f - (v / (noiseVarThresh * 2.2f))).coerceIn(0f, 1f)
                    val shadowBoost = if (rOrig[col] < 72f) 1.0f + 0.30f * (1f - rOrig[col] / 72f) else 1.0f
                    val w = (maxBlend * flatness * shadowBoost).coerceIn(0f, 0.78f)
                    rOrig[col] = (rOrig[col] * (1f - w) + rSmooth[col] * w).coerceIn(0f, 255f)
                }
                y32.put(row, 0, rOrig)
            }
            y32.convertTo(y, CvType.CV_8U)
        } finally {
            runCatching { y32.release() }
            runCatching { ySmooth.release() }
            runCatching { smooth32.release() }
            runCatching { meanLocal.release() }
            runCatching { sqLocal.release() }
            runCatching { meanSq.release() }
            runCatching { variance.release() }
            runCatching { tmp.release() }
        }
    }

    /**
     * Nitidez adaptativa anti-serrilhado em ponto flutuante com coring suave (soft-knee):
     * - Elimina o degrau artificial causado por máscaras binárias (causa raiz de serrilhado).
     * - Limita halos claros e escuros com teto conservador.
     * - Reduz ganho em sombras barulhentas e altas luzes quase saturadas.
     */
    fun applySoftKneeAntiAliasedSharpen(
        y: Mat,
        noiseSigma: Float,
        strength: Float
    ) {
        val y32 = Mat()
        val blur = Mat()
        try {
            y.convertTo(y32, CvType.CV_32F)
            Imgproc.GaussianBlur(y32, blur, Size(0.0, 0.0), 1.05)

            val rows = y.rows()
            val cols = y.cols()
            val rY = FloatArray(cols)
            val rB = FloatArray(cols)
            val coreThresh = (1.6f + noiseSigma * 0.65f).coerceIn(1.5f, 6.0f)
            val haloCap = 12.0f
            val gain = strength.coerceIn(0f, 0.55f)

            for (row in 0 until rows) {
                y32.get(row, 0, rY)
                blur.get(row, 0, rB)
                for (col in 0 until cols) {
                    val luma = rY[col]
                    val diff = luma - rB[col]
                    val ad = abs(diff)
                    if (ad <= coreThresh) continue

                    // Rampa suave em vez de corte binário duro (zero serrilhado/aliasing!)
                    val excess = ad - coreThresh
                    val ramp = (excess / (coreThresh + 2.5f)).coerceIn(0f, 1f)
                    val smoothSign = if (diff >= 0f) 1f else -1f
                    // Compressão tanh-like para evitar halos brancos/pretos em bordas fortes
                    val shaped = (excess / (1f + excess / haloCap)) * ramp * smoothSign
                    val lumaGuard = ((luma - 18f) / 36f).coerceIn(0.18f, 1f) *
                        ((246f - luma) / 28f).coerceIn(0.15f, 1f)
                    rY[col] = (luma + shaped * gain * lumaGuard).coerceIn(0f, 255f)
                }
                y32.put(row, 0, rY)
            }
            y32.convertTo(y, CvType.CV_8U)
        } finally {
            runCatching { y32.release() }
            runCatching { blur.release() }
        }
    }

    private data class LumaNoiseStats(val meanLuma: Float, val noiseSigma: Float)

    private fun estimateLumaAndNoise(y: Mat): LumaNoiseStats {
        val rows = y.rows()
        val cols = y.cols()
        val stepY = max(rows / 64, 2)
        val stepX = max(cols / 64, 2)
        val rPrev = ByteArray(cols)
        val rCurr = ByteArray(cols)
        val rNext = ByteArray(cols)
        var sumLuma = 0.0
        var sumLap = 0.0
        var nLuma = 0
        var nLap = 0

        var row = 2
        while (row < rows - 2) {
            y.get(row - 1, 0, rPrev)
            y.get(row, 0, rCurr)
            y.get(row + 1, 0, rNext)
            var col = 2
            while (col < cols - 2) {
                val c = rCurr[col].toInt() and 0xFF
                val l = rCurr[col - 1].toInt() and 0xFF
                val r = rCurr[col + 1].toInt() and 0xFF
                val u = rPrev[col].toInt() and 0xFF
                val d = rNext[col].toInt() and 0xFF
                sumLuma += c
                nLuma++
                val lap = abs(4 * c - l - r - u - d)
                if (lap < 20) {
                    sumLap += lap
                    nLap++
                }
                col += stepX
            }
            row += stepY
        }
        val mean = if (nLuma > 0) (sumLuma / nLuma).toFloat() else 120f
        // Conversão empírica MAD laplaciano -> sigma gaussiano
        val sigma = if (nLap > 0) ((sumLap / nLap) * 0.36).toFloat() else 1.8f
        return LumaNoiseStats(mean.coerceIn(1f, 254f), sigma.coerceIn(0.4f, 16f))
    }

    private fun computeIsoFactor(iso: Int?, meanLuma: Float): Float {
        if (iso != null && iso > 0) {
            return ((iso - 80f) / 1520f).coerceIn(0f, 1f)
        }
        return ((115f - meanLuma) / 90f).coerceIn(0f, 1f)
    }

    /**
     * Reamostragem única de alta qualidade:
     * - Downscale usa INTER_AREA (antialiasing real!).
     * - Upscale (somente se solicitado explicitamente) usa INTER_LANCZOS4.
     */
    fun resampleOnce(source: Bitmap, targetW: Int, targetH: Int): Bitmap {
        if (source.width == targetW && source.height == targetH) return source
        if (!OpenCvComputationalEngine.ensureInitialized()) {
            return Bitmap.createScaledBitmap(source, targetW, targetH, true)
        }
        val src = Mat()
        val dst = Mat()
        return try {
            Utils.bitmapToMat(source, src)
            val isDownscale = targetW < source.width || targetH < source.height
            val interp = if (isDownscale) Imgproc.INTER_AREA else Imgproc.INTER_LANCZOS4
            Imgproc.resize(src, dst, Size(targetW.toDouble(), targetH.toDouble()), 0.0, 0.0, interp)
            Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888).also {
                Utils.matToBitmap(dst, it)
            }
        } catch (_: Throwable) {
            Bitmap.createScaledBitmap(source, targetW, targetH, true)
        } finally {
            runCatching { src.release() }
            runCatching { dst.release() }
        }
    }
}
