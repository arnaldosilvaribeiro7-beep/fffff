package com.luminacam.app.processing

import android.graphics.Bitmap
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Relatório do detector automático de qualidade da captura.
 * Direciona de forma seletiva quais ajustes computacionais realmente trazem benefício.
 */
data class CaptureQualityReport(
    val meanLuma: Float,
    val sharpnessScore: Float,
    val motionBlurRatio: Float,
    val highlightClipRatio: Float,
    val shadowClipRatio: Float,
    val noiseEstimate: Float,
    val needsDenoise: Boolean,
    val needsMotionDeblur: Boolean,
    val needsLowLight: Boolean,
    val needsSuperRes: Boolean,
    val warningMessage: String?
)

object CaptureQualityDetector {

    fun analyze(bitmap: Bitmap, zoomRatio: Float = 1.0f): CaptureQualityReport {
        val w = bitmap.width
        val h = bitmap.height
        val step = (maxOf(w, h) / 140).coerceAtLeast(1)

        var count = 0
        var sumLuma = 0.0
        var hiClip = 0
        var shClip = 0
        var gxSum = 0.0
        var gySum = 0.0
        var lapSum = 0.0
        var flatNoiseSum = 0.0
        var flatCount = 0

        var y = step
        while (y < h - step) {
            var x = step
            while (x < w - step) {
                val c = lumaAt(bitmap.getPixel(x, y))
                val l = lumaAt(bitmap.getPixel(x - step, y))
                val r = lumaAt(bitmap.getPixel(x + step, y))
                val u = lumaAt(bitmap.getPixel(x, y - step))
                val d = lumaAt(bitmap.getPixel(x, y + step))

                sumLuma += c
                if (c > 0.94f) hiClip++
                if (c < 0.06f) shClip++

                val gx = abs(r - l)
                val gy = abs(d - u)
                val lap = abs(4f * c - l - r - u - d)
                gxSum += gx
                gySum += gy
                lapSum += lap

                if (gx < 0.035f && gy < 0.035f) {
                    flatNoiseSum += lap
                    flatCount++
                }
                count++
                x += step
            }
            y += step
        }

        if (count == 0) {
            return CaptureQualityReport(0.5f, 1f, 1f, 0f, 0f, 0f, false, false, false, false, null)
        }

        val meanLuma = (sumLuma / count).toFloat()
        val sharpness = (lapSum / count).toFloat()
        val gxAvg = (gxSum / count).toFloat().coerceAtLeast(0.0001f)
        val gyAvg = (gySum / count).toFloat().coerceAtLeast(0.0001f)
        val motionRatio = maxOf(gxAvg / gyAvg, gyAvg / gxAvg)
        val hiRatio = hiClip.toFloat() / count.toFloat()
        val shRatio = shClip.toFloat() / count.toFloat()
        val noiseEst = if (flatCount > 0) (flatNoiseSum / flatCount).toFloat() else 0f

        val needsDenoise = noiseEst > 0.022f || meanLuma < 0.30f
        // Borrão de movimento real: baixa nitidez acompanhada de direcionalidade clara
        val needsMotionDeblur = sharpness < 0.055f && motionRatio > 1.24f
        val needsLowLight = meanLuma < 0.32f || shRatio > 0.38f
        val needsSuperRes = zoomRatio >= 1.6f || maxOf(w, h) < 1600

        val warning = when {
            needsMotionDeblur -> "Tremido detectado • aplicando recuperação conservadora"
            hiRatio > 0.22f -> "Altas luzes intensas • preserve os detalhes das áreas claras"
            needsLowLight && noiseEst > 0.03f -> "Pouca luz detectada"
            else -> null
        }

        return CaptureQualityReport(
            meanLuma = meanLuma,
            sharpnessScore = sharpness,
            motionBlurRatio = motionRatio,
            highlightClipRatio = hiRatio,
            shadowClipRatio = shRatio,
            noiseEstimate = noiseEst,
            needsDenoise = needsDenoise,
            needsMotionDeblur = needsMotionDeblur,
            needsLowLight = needsLowLight,
            needsSuperRes = needsSuperRes,
            warningMessage = warning
        )
    }

    private fun lumaAt(pixel: Int): Float {
        val r = (pixel shr 16) and 0xFF
        val g = (pixel shr 8) and 0xFF
        val b = pixel and 0xFF
        return (0.299f * r + 0.587f * g + 0.114f * b) / 255f
    }
}

/**
 * Seleciona automaticamente o melhor quadro de uma sequência multi-quadro
 * avaliando nitidez, estabilidade contra tremido e margem de exposição.
 */
object BestFrameSelector {

    fun selectBestIndex(frames: List<Bitmap>): Int {
        if (frames.size <= 1) return 0
        var bestIdx = 0
        var bestScore = Float.NEGATIVE_INFINITY
        frames.forEachIndexed { idx, bmp ->
            val q = CaptureQualityDetector.analyze(bmp)
            val exposurePenalty = (q.highlightClipRatio * 1.4f + q.shadowClipRatio * 0.9f)
            val motionPenalty = if (q.motionBlurRatio > 1.25f) (q.motionBlurRatio - 1.25f) * 0.45f else 0f
            val score = q.sharpnessScore * 6.0f - exposurePenalty - motionPenalty - q.noiseEstimate * 1.5f
            if (score > bestScore) {
                bestScore = score
                bestIdx = idx
            }
        }
        return bestIdx
    }
}

/**
 * Balanço de branco inteligente conservador:
 * corrige desvios excessivos de luz artificial/fria SEM neutralizar pôr do sol ou golden hour.
 */
object SmartWhiteBalanceAnalyzer {

    fun applyConservativeBalance(bitmap: Bitmap) {
        val w = bitmap.width
        val h = bitmap.height
        val step = (maxOf(w, h) / 64).coerceAtLeast(1)
        var rSum = 0.0
        var gSum = 0.0
        var bSum = 0.0
        var n = 0

        var y = 0
        while (y < h) {
            var x = 0
            while (x < w) {
                val p = bitmap.getPixel(x, y)
                rSum += (p shr 16) and 0xFF
                gSum += (p shr 8) and 0xFF
                bSum += p and 0xFF
                n++
                x += step
            }
            y += step
        }
        if (n == 0) return

        val rAvg = (rSum / n).toFloat().coerceAtLeast(1f)
        val gAvg = (gSum / n).toFloat().coerceAtLeast(1f)
        val bAvg = (bSum / n).toFloat().coerceAtLeast(1f)

        // Preserva luz dourada natural (pôr do sol): R significativamente acima de B
        val isGoldenScene = (rAvg / bAvg) in 1.18f..1.55f && gAvg > bAvg
        if (isGoldenScene) return

        val target = (rAvg + gAvg + bAvg) / 3f
        val rGain = (1f + ((target / rAvg) - 1f) * 0.35f).coerceIn(0.90f, 1.10f)
        val gGain = (1f + ((target / gAvg) - 1f) * 0.25f).coerceIn(0.94f, 1.06f)
        val bGain = (1f + ((target / bAvg) - 1f) * 0.35f).coerceIn(0.90f, 1.10f)

        if (abs(rGain - 1f) < 0.02f && abs(bGain - 1f) < 0.02f) return

        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        for (i in pixels.indices) {
            val p = pixels[i]
            val r = (((p shr 16) and 0xFF) * rGain).roundToInt().coerceIn(0, 255)
            val g = (((p shr 8) and 0xFF) * gGain).roundToInt().coerceIn(0, 255)
            val b = ((p and 0xFF) * bGain).roundToInt().coerceIn(0, 255)
            pixels[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
        bitmap.setPixels(pixels, 0, w, 0, 0, w, h)
    }
}

/**
 * Fallback conservador de restauração de nitidez quando borrão de movimento é detectado
 * e o modelo neural de deblur não está disponível nesta distribuição.
 */
object ConservativeDeblurFallback {

    fun applyMild(bitmap: Bitmap) {
        val w = bitmap.width
        val h = bitmap.height
        if (w < 8 || h < 8) return
        val src = IntArray(w * h)
        val out = IntArray(w * h)
        bitmap.getPixels(src, 0, w, 0, 0, w, h)
        src.copyInto(out)

        val amount = 0.28f // conservador para evitar halos e texturas artificiais
        for (y in 1 until h - 1) {
            val row = y * w
            for (x in 1 until w - 1) {
                val idx = row + x
                val c = src[idx]
                val l = src[idx - 1]
                val r = src[idx + 1]
                val u = src[idx - w]
                val d = src[idx + w]

                val rc = (c shr 16) and 0xFF
                val gc = (c shr 8) and 0xFF
                val bc = c and 0xFF

                val rBlur = (((l shr 16) and 0xFF) + ((r shr 16) and 0xFF) + ((u shr 16) and 0xFF) + ((d shr 16) and 0xFF)) * 0.25f
                val gBlur = (((l shr 8) and 0xFF) + ((r shr 8) and 0xFF) + ((u shr 8) and 0xFF) + ((d shr 8) and 0xFF)) * 0.25f
                val bBlur = ((l and 0xFF) + (r and 0xFF) + (u and 0xFF) + (d and 0xFF)) * 0.25f

                val rn = (rc + (rc - rBlur) * amount).roundToInt().coerceIn(0, 255)
                val gn = (gc + (gc - gBlur) * amount).roundToInt().coerceIn(0, 255)
                val bn = (bc + (bc - bBlur) * amount).roundToInt().coerceIn(0, 255)
                out[idx] = (0xFF shl 24) or (rn shl 16) or (gn shl 8) or bn
            }
        }
        bitmap.setPixels(out, 0, w, 0, 0, w, h)
    }
}
