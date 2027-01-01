package com.luminacam.app.processing

import android.graphics.Bitmap
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.pow

/**
 * Renderização Fotográfica de Alta Qualidade (natural, realista e ideal como base para Snapseed).
 *
 * Opera em precisão float32 no espaço CIE Lab dentro do OpenCV nativo C++ (baixo uso de RAM
 * e sem banding tonal em céu, nuvens ou sombras):
 *
 * A. Reconstrução tonal suave (recupera sombras sem acinzentar pretos, comprime altas luzes sem halo)
 * B. Balanço de branco conservador e separação natural de cores (verdes, azuis e tons terrosos)
 * C. Microcontraste orgânico multi-escala (sem estética HDR artificial nem aspecto de pintura)
 * D. Redução de ruído adaptativa (evita denoise duplo quando já fundido pelo Smart RAW)
 * E. Nitidez final mínima protegida por limiar SNR (preserva latitude para edição no Snapseed)
 */
object HighQualityPhotoRenderer {

    fun renderInPlace(
        bitmap: Bitmap,
        alreadyMultiFrameFused: Boolean = false,
        iso: Int? = null,
        exposureTimeNs: Long? = null
    ): Boolean {
        if (!OpenCvComputationalEngine.ensureInitialized()) return false
        val rgba = Mat()
        val rgb = Mat()
        val rgbFloat = Mat()
        val lab = Mat()
        val labChannels = ArrayList<Mat>(3)

        return try {
            Utils.bitmapToMat(bitmap, rgba)
            Imgproc.cvtColor(rgba, rgb, Imgproc.COLOR_RGBA2RGB)
            rgb.convertTo(rgbFloat, CvType.CV_32FC3, 1.0 / 255.0)
            rgb.release()

            // A. Balanço de branco conservador (preserva golden hour e folhagens naturais)
            applyConservativeWhiteBalanceFloat(rgbFloat)

            // Converte para CIE Lab float32 (L em 0..100, a/b em -128..127)
            Imgproc.cvtColor(rgbFloat, lab, Imgproc.COLOR_RGB2Lab)
            rgbFloat.release()
            Core.split(lab, labChannels)
            if (labChannels.size != 3) return false

            val l = labChannels[0]
            val a = labChannels[1]
            val b = labChannels[2]

            // Mede nível de ruído, ISO real (quando disponível) e luminância da cena
            val noiseSigma = estimateChannelNoise(l)
            val meanL = Core.mean(l).`val`[0].toFloat().coerceIn(5f, 95f)
            val darkFactor = ((50f - meanL) / 38f).coerceIn(0f, 1f)
            val isoFactor = if (iso != null && iso > 0) {
                ((iso - 100f) / 1500f).coerceIn(0f, 1f)
            } else {
                darkFactor * 0.7f
            }
            @Suppress("UNUSED_VARIABLE")
            val hasLongExposure = (exposureTimeNs ?: 0L) >= 100_000_000L

            // D. Redução de ruído adaptativa (nunca aplica denoise agressivo nem duplo após Smart RAW!)
            val chromaSigma = if (alreadyMultiFrameFused) {
                (0.75 + isoFactor * 0.45).coerceIn(0.7, 1.3)
            } else {
                (1.1 + max(darkFactor, isoFactor) * 1.4).coerceIn(1.0, 2.6)
            }
            Imgproc.GaussianBlur(a, a, Size(0.0, 0.0), chromaSigma)
            Imgproc.GaussianBlur(b, b, Size(0.0, 0.0), chromaSigma)

            if (!alreadyMultiFrameFused && (noiseSigma > 0.85f || isoFactor > 0.35f)) {
                val lSmooth = Mat()
                val sigmaColor = (2.0 + noiseSigma * 1.6 + isoFactor * 2.0).coerceIn(2.0, 6.2)
                Imgproc.bilateralFilter(l, lSmooth, 5, sigmaColor, 3.5)
                val blend = (0.14 + max(darkFactor, isoFactor) * 0.24).coerceIn(0.12, 0.40)
                Core.addWeighted(l, 1.0 - blend, lSmooth, blend, 0.0, l)
                lSmooth.release()
            }

            // A. Reconstrução tonal suave em float32 (sombras + roll-off de altas luzes + midtone natural)
            reconstructTonesFloat(l, darkFactor)

            // C. Microcontraste orgânico multi-escala (sem halo, sem aparência de pintura)
            enhanceNaturalMicrocontrast(l)

            // B. Separação suave de cores próximas (verdes, azuis e terrosos) sem saturação exagerada
            applyNaturalColorSeparation(a, b, l)

            // E. Nitidez conservadora com rampa suave (soft-knee, sem serrilhado nem halos)
            applyConservativeOutputSharpen(l, noiseSigma + isoFactor * 1.1f)

            // Reconverte Lab float32 -> RGB 8-bit preservando profundidade tonal sem banding
            val merged = Mat()
            val outRgbF = Mat()
            val outRgb8 = Mat()
            Core.merge(labChannels, merged)
            Imgproc.cvtColor(merged, outRgbF, Imgproc.COLOR_Lab2RGB)
            merged.release()

            // Clampa com segurança em 0..1 e converte para 8-bit
            Core.max(outRgbF, org.opencv.core.Scalar(0.0, 0.0, 0.0), outRgbF)
            Core.min(outRgbF, org.opencv.core.Scalar(1.0, 1.0, 1.0), outRgbF)
            outRgbF.convertTo(outRgb8, CvType.CV_8UC3, 255.0)
            outRgbF.release()
            Imgproc.cvtColor(outRgb8, rgba, Imgproc.COLOR_RGB2RGBA)
            outRgb8.release()
            Utils.matToBitmap(rgba, bitmap)
            true
        } catch (_: Throwable) {
            false
        } finally {
            runCatching { rgba.release() }
            runCatching { rgb.release() }
            runCatching { rgbFloat.release() }
            runCatching { lab.release() }
            labChannels.forEach { runCatching { it.release() } }
        }
    }

    /**
     * Balanço de branco conservador (gray-world com peso de 24% para preservar luz natural da cena).
     */
    private fun applyConservativeWhiteBalanceFloat(rgbFloat: Mat) {
        val mean = Core.mean(rgbFloat).`val`
        val mr = mean[0].toFloat().coerceAtLeast(0.01f)
        val mg = mean[1].toFloat().coerceAtLeast(0.01f)
        val mb = mean[2].toFloat().coerceAtLeast(0.01f)
        val avg = (mr + mg + mb) / 3f

        // Evita corrigir cenas intencionalmente muito quentes ou frias (pôr do sol, amanhecer)
        val tintSpread = max(abs(mr - mg), abs(mb - mg))
        val strength = if (tintSpread > 0.14f) 0.12f else 0.24f

        val gR = (1f + ((avg / mr) - 1f) * strength).coerceIn(0.90f, 1.12f)
        val gG = (1f + ((avg / mg) - 1f) * strength).coerceIn(0.93f, 1.08f)
        val gB = (1f + ((avg / mb) - 1f) * strength).coerceIn(0.90f, 1.12f)

        val channels = ArrayList<Mat>(3)
        Core.split(rgbFloat, channels)
        if (channels.size == 3) {
            Core.multiply(channels[0], org.opencv.core.Scalar(gR.toDouble()), channels[0])
            Core.multiply(channels[1], org.opencv.core.Scalar(gG.toDouble()), channels[1])
            Core.multiply(channels[2], org.opencv.core.Scalar(gB.toDouble()), channels[2])
            Core.merge(channels, rgbFloat)
        }
        channels.forEach { runCatching { it.release() } }
    }

    /**
     * Curva tonal suave processada por linhas (baixo uso de RAM):
     * - Levanta sombras profundas sem transformar preto em cinza leitoso.
     * - Comprime altas luzes suavemente preservando detalhes de nuvens e céu.
     */
    private fun reconstructTonesFloat(l: Mat, darkFactor: Float) {
        val rows = l.rows()
        val cols = l.cols()
        val row = FloatArray(cols)
        val shadowLift = 0.08f + darkFactor * 0.10f
        val highlightCompress = 0.09f

        for (y in 0 until rows) {
            l.get(y, 0, row)
            for (x in 0 until cols) {
                var v = (row[x] / 100f).coerceIn(0f, 1f)
                // Recuperação de sombras concentrada em 0.05..0.42
                if (v < 0.45f) {
                    val weight = ((0.45f - v) / 0.45f).pow(1.6f) * (v * 6f).coerceIn(0f, 1f)
                    v += shadowLift * weight * (0.45f - v) * 1.4f
                }
                // Compressão suave de altas luzes acima de 0.68
                if (v > 0.68f) {
                    val t = (v - 0.68f) / 0.32f
                    v -= highlightCompress * t * t * 0.65f
                }
                // Curva S quase imperceptível para transições ricas sem perder latitude
                val s = v - 0.018f * kotlin.math.sin(2.0 * Math.PI * v).toFloat()
                row[x] = (s * 100f).coerceIn(0f, 100f)
            }
            l.put(y, 0, row)
        }
    }

    /**
     * Microcontraste suave em duas escalas com teto anti-halo para manter folhas, pedras,
     * nuvens e construções naturais e tridimensionais.
     */
    private fun enhanceNaturalMicrocontrast(l: Mat) {
        val blurFine = Mat()
        val blurMid = Mat()
        try {
            Imgproc.GaussianBlur(l, blurFine, Size(0.0, 0.0), 4.0)
            Imgproc.GaussianBlur(l, blurMid, Size(0.0, 0.0), 18.0)

            val rows = l.rows()
            val cols = l.cols()
            val rL = FloatArray(cols)
            val rF = FloatArray(cols)
            val rM = FloatArray(cols)
            for (y in 0 until rows) {
                l.get(y, 0, rL)
                blurFine.get(y, 0, rF)
                blurMid.get(y, 0, rM)
                for (x in 0 until cols) {
                    val base = rL[x]
                    // Atenua em sombras muito escuras e altas luzes quase brancas
                    val midMask = ((base - 8f) / 22f).coerceIn(0f, 1f) * ((95f - base) / 22f).coerceIn(0f, 1f)
                    val dFine = (base - rF[x]).coerceIn(-8f, 8f) * 0.18f
                    val dMid = (base - rM[x]).coerceIn(-12f, 12f) * 0.11f
                    rL[x] = (base + (dFine + dMid) * midMask).coerceIn(0f, 100f)
                }
                l.put(y, 0, rL)
            }
        } finally {
            runCatching { blurFine.release() }
            runCatching { blurMid.release() }
        }
    }

    /**
     * Vibrância natural com separação entre tons próximos (sem exagerar saturação).
     */
    private fun applyNaturalColorSeparation(a: Mat, b: Mat, l: Mat) {
        val rows = a.rows()
        val cols = a.cols()
        val rA = FloatArray(cols)
        val rB = FloatArray(cols)
        val rL = FloatArray(cols)
        for (y in 0 until rows) {
            a.get(y, 0, rA)
            b.get(y, 0, rB)
            l.get(y, 0, rL)
            for (x in 0 until cols) {
                val av = rA[x]
                val bv = rB[x]
                val chroma = kotlin.math.sqrt(av * av + bv * bv)
                // Boost sutil apenas em cores de baixa/média saturação (protege pele e evita neon)
                val satGuard = (1f - (chroma / 55f).coerceIn(0f, 0.85f))
                val lumaGuard = ((rL[x] - 6f) / 18f).coerceIn(0.15f, 1f)
                val boost = 1.0f + 0.085f * satGuard * lumaGuard
                rA[x] = (av * boost).coerceIn(-127f, 127f)
                rB[x] = (bv * boost).coerceIn(-127f, 127f)
            }
            a.put(y, 0, rA)
            b.put(y, 0, rB)
        }
    }

    private fun applyConservativeOutputSharpen(l: Mat, noiseSigma: Float) {
        val blur = Mat()
        try {
            Imgproc.GaussianBlur(l, blur, Size(0.0, 0.0), 1.05)
            val rows = l.rows()
            val cols = l.cols()
            val rL = FloatArray(cols)
            val rB = FloatArray(cols)
            val kneeLow = (0.40f + noiseSigma * 0.30f).coerceIn(0.35f, 1.25f)
            val kneeHigh = kneeLow + 1.6f
            val gain = if (noiseSigma > 2.4f) 0.14f else 0.20f

            for (y in 0 until rows) {
                l.get(y, 0, rL)
                blur.get(y, 0, rB)
                for (x in 0 until cols) {
                    val diff = rL[x] - rB[x]
                    val ad = abs(diff)
                    // Rampa contínua (soft-knee) em vez de corte binário para evitar serrilhado
                    val coring = ((ad - kneeLow) / (kneeHigh - kneeLow)).coerceIn(0f, 1f)
                    if (coring <= 0f) continue
                    val smoothWeight = coring * coring * (3f - 2f * coring)
                    // Compressão anti-halo (tanh-like) para bordas finas e cabelos
                    val capped = diff / (1f + ad / 5.5f)
                    val lumaMask = ((rL[x] - 8f) / 24f).coerceIn(0.22f, 1f)
                    rL[x] = (rL[x] + capped * gain * smoothWeight * lumaMask).coerceIn(0f, 100f)
                }
                l.put(y, 0, rL)
            }
        } finally {
            runCatching { blur.release() }
        }
    }

    private fun estimateChannelNoise(l: Mat): Float {
        val rows = l.rows()
        val cols = l.cols()
        val stepY = max(rows / 64, 2)
        val stepX = max(cols / 64, 2)
        val rPrev = FloatArray(cols)
        val rCurr = FloatArray(cols)
        val rNext = FloatArray(cols)
        var sum = 0.0
        var count = 0
        var y = 2
        while (y < rows - 2) {
            l.get(y - 1, 0, rPrev)
            l.get(y, 0, rCurr)
            l.get(y + 1, 0, rNext)
            var x = 2
            while (x < cols - 2) {
                val lap = abs(4f * rCurr[x] - rCurr[x - 1] - rCurr[x + 1] - rPrev[x] - rNext[x])
                if (lap < 6f) {
                    sum += lap
                    count++
                }
                x += stepX
            }
            y += stepY
        }
        return if (count > 0) (sum / count).toFloat() * 0.65f else 0.8f
    }
}
