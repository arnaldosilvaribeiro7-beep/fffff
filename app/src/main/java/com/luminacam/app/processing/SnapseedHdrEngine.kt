package com.luminacam.app.processing

import android.graphics.Bitmap
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.tanh

data class HdrScapeParams(
    val strength: Float = 0.55f,
    val detailStructure: Float = 0.50f,
    val shadowRecovery: Float = 0.55f,
    val highlightControl: Float = 0.50f,
    val colorPreservation: Float = 0.80f
)

/**
 * Motor tonal real inspirado no HDR Scape do Snapseed.
 * Opera em resolução nativa completa (sem reduzir a saída) combinando:
 * 1. Conversão para espaço CIE Lab (preserva matiz e cores naturais sem desviar tons).
 * 2. Tone mapping local multi-escala (macro-iluminação + microcontraste/estrutura).
 * 3. Supressão de halos via atenuação suave em bordas de alto contraste.
 * 4. Recuperação de sombras com proteção de pretos profundos e compressão suave de altas luzes.
 * 5. Preservação natural de cores (evita supersaturação em altas luzes e tons de pele).
 * 6. Nitidez adaptativa condicionada ao ruído local.
 */
object SnapseedHdrEngine {

    fun applyInPlace(bitmap: Bitmap, params: HdrScapeParams): Boolean {
        val strength = params.strength.coerceIn(0f, 1f)
        if (strength <= 0.02f || bitmap.width < 16 || bitmap.height < 16) return false

        val appliedCv = if (OpenCvComputationalEngine.ensureInitialized()) {
            applyOpenCvLabHdrScape(bitmap, params)
        } else {
            false
        }
        return if (appliedCv) true else applyKotlinFallbackHdrScape(bitmap, params)
    }

    private fun applyOpenCvLabHdrScape(bitmap: Bitmap, params: HdrScapeParams): Boolean {
        val w = bitmap.width
        val h = bitmap.height
        val rgba = Mat()
        val rgb = Mat()
        val lab = Mat()
        val lab32 = Mat()
        val channels = ArrayList<Mat>(3)
        val lBaseMacroSmall = Mat()
        val lSmall = Mat()
        val lMacro = Mat()
        val lMedium = Mat()
        val lFine = Mat()
        val outLab = Mat()
        val outLab8 = Mat()
        val outRgb = Mat()

        return try {
            Utils.bitmapToMat(bitmap, rgba)
            Imgproc.cvtColor(rgba, rgb, Imgproc.COLOR_RGBA2RGB)
            Imgproc.cvtColor(rgb, lab, Imgproc.COLOR_RGB2Lab)
            lab.convertTo(lab32, CvType.CV_32FC3)
            Core.split(lab32, channels)
            if (channels.size != 3) return false

            val lMat = channels[0] // Range 0..255 (OpenCV 8-bit Lab scale converted to float)
            val aMat = channels[1] // ~128 neutral
            val bMat = channels[2] // ~128 neutral

            // Mapa macro de iluminação calculado em pirâmide do canal L (preserva 100% da resolução final!)
            val pyramidMax = 384f
            val minDim = min(w, h).toFloat()
            val pyrScale = (pyramidMax / maxOf(w, h).toFloat()).coerceIn(0.08f, 1f)
            val sw = (w * pyrScale).roundToInt().coerceAtLeast(16)
            val sh = (h * pyrScale).roundToInt().coerceAtLeast(16)
            Imgproc.resize(lMat, lSmall, Size(sw.toDouble(), sh.toDouble()), 0.0, 0.0, Imgproc.INTER_AREA)
            val macroSigma = (min(sw, sh) * 0.085).coerceIn(4.0, 32.0)
            Imgproc.GaussianBlur(lSmall, lBaseMacroSmall, Size(0.0, 0.0), macroSigma)
            Imgproc.resize(lBaseMacroSmall, lMacro, Size(w.toDouble(), h.toDouble()), 0.0, 0.0, Imgproc.INTER_LINEAR)

            // Mapa médio de estrutura / profundidade tonal (local contrast estilo HDR Scape)
            val medSigma = (minDim * 0.011).coerceIn(2.8, 18.0)
            Imgproc.GaussianBlur(lMat, lMedium, Size(0.0, 0.0), medSigma)

            // Mapa fino para microcontraste e nitidez adaptativa de texturas
            val fineSigma = 1.25
            Imgproc.GaussianBlur(lMat, lFine, Size(0.0, 0.0), fineSigma)

            val count = w * h
            val lArr = FloatArray(count)
            val macroArr = FloatArray(count)
            val medArr = FloatArray(count)
            val fineArr = FloatArray(count)
            val aArr = FloatArray(count)
            val bArr = FloatArray(count)

            lMat.get(0, 0, lArr)
            lMacro.get(0, 0, macroArr)
            lMedium.get(0, 0, medArr)
            lFine.get(0, 0, fineArr)
            aMat.get(0, 0, aArr)
            bMat.get(0, 0, bArr)

            val s = params.strength.coerceIn(0f, 1f)
            val detailAmt = params.detailStructure.coerceIn(0f, 1f) * s
            val shadowAmt = params.shadowRecovery.coerceIn(0f, 1f) * s
            val highlightAmt = params.highlightControl.coerceIn(0f, 1f) * s
            val colorKeep = params.colorPreservation.coerceIn(0f, 1f)

            val outL = FloatArray(count)
            val outA = FloatArray(count)
            val outB = FloatArray(count)

            for (i in 0 until count) {
                val origL = (lArr[i] / 255f).coerceIn(0f, 1f)
                val macL = (macroArr[i] / 255f).coerceIn(0f, 1f)
                val medL = (medArr[i] / 255f).coerceIn(0f, 1f)
                val finL = (fineArr[i] / 255f).coerceIn(0f, 1f)

                // 1. Tone mapping local adaptativo (aproxima sombras e altas luzes do ponto médio com proteção de contraste global)
                val localBias = (0.5f - macL) // positivo em sombras locais, negativo em áreas claras locais
                val shadowMask = (1f - origL).pow(1.65f) * (1f - exp(-origL * 9f)) // protege pretos profundos contra lavagem
                val highlightMask = origL.pow(1.65f)

                var mappedL = origL
                // Recuperação de sombras
                mappedL += localBias.coerceAtLeast(0f) * shadowMask * (0.34f + 0.52f * shadowAmt)
                mappedL += shadowMask * (0.14f * shadowAmt)

                // Controle de altas luzes (recupera céu e superfícies estouradas sem acinzentar)
                mappedL += localBias.coerceAtMost(0f) * highlightMask * (0.32f + 0.52f * highlightAmt)
                if (origL > 0.62f) {
                    val over = (origL - 0.62f) / 0.38f
                    mappedL -= over * over * (0.11f * highlightAmt)
                }

                // 2. Realce de profundidade/estrutura local com supressão de halos (tanh)
                val structureDiff = origL - medL
                val absStruct = abs(structureDiff)
                // Reduz ganho quando a diferença de borda é extrema (evita halo claro/escuro ao redor de objetos)
                val haloGuard = exp(-(absStruct * absStruct) / 0.035f)
                val structGain = (0.28f + 0.88f * detailAmt) * haloGuard
                val structDelta = (tanh((structureDiff * 5.2f).toDouble()).toFloat() / 5.2f) * structGain

                // 3. Microcontraste / nitidez adaptativa gated contra ruído em áreas escuras e lisas
                val fineDiff = origL - finL
                val absFine = abs(fineDiff)
                val snrWeight = ((origL - 0.06f) / 0.22f).coerceIn(0.15f, 1f)
                val noiseGate = 0.008f
                val fineDelta = if (absFine > noiseGate) {
                    val sign = if (fineDiff >= 0f) 1f else -1f
                    val gated = sign * (absFine - noiseGate).coerceAtMost(0.09f)
                    gated * (0.42f + 0.92f * detailAmt) * snrWeight
                } else {
                    0f
                }

                // 4. S-curve sutil de contraste final para evitar aparência lavada de HDR artificial
                var finalL = (mappedL + structDelta + fineDelta).coerceIn(0f, 1f)
                val contrastMix = 0.14f * s
                val sCurve = finalL * finalL * (3f - 2f * finalL)
                finalL = (finalL * (1f - contrastMix) + sCurve * contrastMix).coerceIn(0f, 1f)

                outL[i] = finalL * 255f

                // 5. Preservação natural de cores e saturação equilibrada (evita tons artificiais/pele laranja)
                val ca = aArr[i] - 128f
                val cb = bArr[i] - 128f
                val chromaMag = kotlin.math.sqrt(ca * ca + cb * cb) / 128f
                // Protege áreas já muito saturadas e peles quentes de exagero
                val isSkinLike = ca > 4f && ca < 34f && cb > 8f && cb < 42f
                val satCap = if (isSkinLike) 0.55f else 1.0f
                val lumaDelta = abs(finalL - origL)
                val satBoost = 1f + s * (0.10f + lumaDelta * 0.22f) * (1f - chromaMag * 0.55f).coerceIn(0.2f, 1f) * satCap * colorKeep
                val highProtect = if (finalL > 0.85f) 1f - ((finalL - 0.85f) / 0.15f) * 0.22f else 1f
                val finalSat = (satBoost * highProtect).coerceIn(0.85f, 1.24f)

                outA[i] = (128f + ca * finalSat).coerceIn(0f, 255f)
                outB[i] = (128f + cb * finalSat).coerceIn(0f, 255f)
            }

            lMat.put(0, 0, outL)
            aMat.put(0, 0, outA)
            bMat.put(0, 0, outB)

            Core.merge(channels, outLab)
            outLab.convertTo(outLab8, CvType.CV_8UC3)
            Imgproc.cvtColor(outLab8, outRgb, Imgproc.COLOR_Lab2RGB)
            Imgproc.cvtColor(outRgb, rgba, Imgproc.COLOR_RGB2RGBA)
            Utils.matToBitmap(rgba, bitmap)
            true
        } catch (_: Throwable) {
            false
        } finally {
            runCatching { rgba.release() }
            runCatching { rgb.release() }
            runCatching { lab.release() }
            runCatching { lab32.release() }
            channels.forEach { runCatching { it.release() } }
            runCatching { lSmall.release() }
            runCatching { lBaseMacroSmall.release() }
            runCatching { lMacro.release() }
            runCatching { lMedium.release() }
            runCatching { lFine.release() }
            runCatching { outLab.release() }
            runCatching { outLab8.release() }
            runCatching { outRgb.release() }
        }
    }

    /**
     * Fallback puro em Kotlin preservando luminância e cor em resolução nativa,
     * caso a biblioteca nativa OpenCV não esteja disponível.
     */
    private fun applyKotlinFallbackHdrScape(bitmap: Bitmap, params: HdrScapeParams): Boolean {
        return try {
            val w = bitmap.width
            val h = bitmap.height
            val count = w * h
            val pixels = IntArray(count)
            bitmap.getPixels(pixels, 0, w, 0, 0, w, h)

            val luma = FloatArray(count)
            for (i in 0 until count) {
                val p = pixels[i]
                luma[i] = (0.299f * ((p shr 16) and 0xFF) +
                    0.587f * ((p shr 8) and 0xFF) +
                    0.114f * (p and 0xFF)) / 255f
            }

            // Box blur separável 5x5 para estrutura local
            val tmp = FloatArray(count)
            val blur = FloatArray(count)
            val rad = 3
            for (y in 0 until h) {
                val row = y * w
                for (x in 0 until w) {
                    var sum = 0f
                    var n = 0
                    for (dx in -rad..rad) {
                        val xx = (x + dx).coerceIn(0, w - 1)
                        sum += luma[row + xx]
                        n++
                    }
                    tmp[row + x] = sum / n
                }
            }
            for (y in 0 until h) {
                val row = y * w
                for (x in 0 until w) {
                    var sum = 0f
                    var n = 0
                    for (dy in -rad..rad) {
                        val yy = (y + dy).coerceIn(0, h - 1)
                        sum += tmp[yy * w + x]
                        n++
                    }
                    blur[row + x] = sum / n
                }
            }

            val s = params.strength.coerceIn(0f, 1f)
            val detailAmt = params.detailStructure.coerceIn(0f, 1f) * s
            val shadowAmt = params.shadowRecovery.coerceIn(0f, 1f) * s
            val highlightAmt = params.highlightControl.coerceIn(0f, 1f) * s

            for (i in 0 until count) {
                val origL = luma[i]
                val locL = blur[i]
                val shadowMask = (1f - origL).pow(1.6f) * (1f - exp(-origL * 8f))
                val hiMask = origL.pow(1.6f)
                val diff = origL - locL
                val haloGuard = exp(-(diff * diff) / 0.03f)

                var targetL = origL +
                    shadowMask * 0.24f * shadowAmt -
                    hiMask * 0.16f * highlightAmt +
                    diff * (0.45f + 0.85f * detailAmt) * haloGuard
                targetL = targetL.coerceIn(0f, 1f)
                val ratio = if (origL > 0.004f) targetL / origL else 1f

                val p = pixels[i]
                var r = (((p shr 16) and 0xFF) / 255f) * ratio
                var g = (((p shr 8) and 0xFF) / 255f) * ratio
                var b = ((p and 0xFF) / 255f) * ratio

                val avg = (r + g + b) / 3f
                val sat = 1f + 0.10f * s * params.colorPreservation.coerceIn(0f, 1f)
                r = (avg + (r - avg) * sat).coerceIn(0f, 1f)
                g = (avg + (g - avg) * sat).coerceIn(0f, 1f)
                b = (avg + (b - avg) * sat).coerceIn(0f, 1f)

                pixels[i] = (0xFF shl 24) or
                    ((r * 255f).roundToInt() shl 16) or
                    ((g * 255f).roundToInt() shl 8) or
                    (b * 255f).roundToInt()
            }
            bitmap.setPixels(pixels, 0, w, 0, 0, w, h)
            true
        } catch (_: Throwable) {
            false
        }
    }
}
