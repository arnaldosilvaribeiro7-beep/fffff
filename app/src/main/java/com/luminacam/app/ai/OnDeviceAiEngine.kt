package com.luminacam.app.ai

import android.graphics.Bitmap
import kotlin.math.hypot
import kotlin.math.roundToInt

enum class DetectedSceneCategory(
    val label: String,
    val contrastDelta: Float,
    val saturationDelta: Float,
    val sharpnessDelta: Float,
    val denoiseDelta: Float,
    val warmthDelta: Float
) {
    GENERAL("Geral", 0f, 0f, 0f, 0f, 0f),
    LANDSCAPE("Paisagem", 0.05f, 0.07f, 0.07f, -0.04f, 0.0f),
    PERSON("Retrato", -0.02f, 0.02f, -0.03f, 0.06f, 0.010f),
    SKY("Céu", 0.04f, 0.05f, 0.02f, 0.05f, -0.010f),
    VEGETATION("Vegetação", 0.04f, 0.06f, 0.05f, 0.0f, 0.0f),
    INDOOR("Ambiente Interno", 0.02f, 0.0f, 0.0f, 0.10f, 0.008f),
    NIGHT("Noturno", 0.04f, -0.02f, -0.04f, 0.18f, -0.006f)
}

/**
 * Classificação óptica clássica de cena e efeito suave de profundidade óptica para retratos.
 * Não utiliza mais MobileNetV4 nem MediaPipe Selfie Multiclass (removidos conforme solicitado).
 * O único modelo neural ativo no LuminaCam é o Real-ESRGAN-x4plus (ONNX).
 */
object OnDeviceAiEngine {

    fun classifyFromMetrics(
        averageLuma: Float,
        blueSkyRatio: Float,
        greenRatio: Float,
        topLuma: Float,
        bottomLuma: Float
    ): DetectedSceneCategory = when {
        averageLuma < 52f -> DetectedSceneCategory.NIGHT
        blueSkyRatio > 0.28f && topLuma > bottomLuma -> DetectedSceneCategory.SKY
        greenRatio > 0.28f -> DetectedSceneCategory.VEGETATION
        blueSkyRatio > 0.20f -> DetectedSceneCategory.LANDSCAPE
        topLuma > 210f && bottomLuma < 110f -> DetectedSceneCategory.INDOOR
        else -> DetectedSceneCategory.GENERAL
    }

    /**
     * Aplica ajustes sutis derivados das métricas ópticas de luminância e cor da cena.
     */
    fun applySceneAdjustments(bitmap: Bitmap, category: DetectedSceneCategory) {
        if (category == DetectedSceneCategory.GENERAL) return
        val w = bitmap.width
        val h = bitmap.height
        val count = w * h
        val pixels = IntArray(count)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)

        val c = 1f + category.contrastDelta
        val sat = (1f + category.saturationDelta).coerceIn(0.65f, 1.30f)
        val rMul = (1f + category.warmthDelta).coerceIn(0.92f, 1.10f)
        val bMul = (1f - category.warmthDelta).coerceIn(0.92f, 1.10f)

        for (i in 0 until count) {
            val px = pixels[i]
            var r = (((px shr 16) and 0xFF) / 255f - 0.5f) * c + 0.5f
            var g = (((px shr 8) and 0xFF) / 255f - 0.5f) * c + 0.5f
            var b = ((px and 0xFF) / 255f - 0.5f) * c + 0.5f
            r *= rMul
            b *= bMul
            val luma = 0.299f * r + 0.587f * g + 0.114f * b
            r = (luma + (r - luma) * sat).coerceIn(0f, 1f)
            g = (luma + (g - luma) * sat).coerceIn(0f, 1f)
            b = (luma + (b - luma) * sat).coerceIn(0f, 1f)
            pixels[i] = (0xFF shl 24) or
                ((r * 255f).roundToInt() shl 16) or
                ((g * 255f).roundToInt() shl 8) or
                (b * 255f).roundToInt()
        }
        bitmap.setPixels(pixels, 0, w, 0, 0, w, h)
    }

    /**
     * Desfoque óptico suave ponderado radialmente (fallback clássico para retratos,
     * sem depender do modelo MediaPipe Selfie Multiclass removido).
     */
    fun applyOpticalPortraitBokeh(source: Bitmap, blurStrength: Float): Bitmap? {
        if (blurStrength <= 0.03f) return null
        val w = source.width
        val h = source.height
        val downScale = (5f + blurStrength * 12f).roundToInt().coerceIn(4, 20)
        val bw = (w / downScale).coerceAtLeast(16)
        val bh = (h / downScale).coerceAtLeast(16)
        val small = Bitmap.createScaledBitmap(source, bw, bh, true)
        val blurred = Bitmap.createScaledBitmap(small, w, h, true)
        small.recycle()

        val origPx = IntArray(w * h)
        val blurPx = IntArray(w * h)
        source.getPixels(origPx, 0, w, 0, 0, w, h)
        blurred.getPixels(blurPx, 0, w, 0, 0, w, h)
        blurred.recycle()

        val cx = w * 0.5f
        val cy = h * 0.44f
        val rx = (w * 0.40f).coerceAtLeast(1f)
        val ry = (h * 0.46f).coerceAtLeast(1f)

        for (y in 0 until h) {
            val dy = (y - cy) / ry
            val rowOff = y * w
            for (x in 0 until w) {
                val dx = (x - cx) / rx
                val dist = hypot(dx, dy)
                val bg = ((dist - 0.58f) / 0.65f).coerceIn(0f, 1f) * blurStrength.coerceIn(0f, 1f)
                if (bg <= 0.01f) continue
                val smoothBg = bg * bg * (3f - 2f * bg)
                val fg = 1f - smoothBg
                val o = origPx[rowOff + x]
                val b = blurPx[rowOff + x]
                val r = (((o shr 16) and 0xFF) * fg + ((b shr 16) and 0xFF) * smoothBg).roundToInt().coerceIn(0, 255)
                val g = (((o shr 8) and 0xFF) * fg + ((b shr 8) and 0xFF) * smoothBg).roundToInt().coerceIn(0, 255)
                val bl = ((o and 0xFF) * fg + (b and 0xFF) * smoothBg).roundToInt().coerceIn(0, 255)
                origPx[rowOff + x] = (0xFF shl 24) or (r shl 16) or (g shl 8) or bl
            }
        }
        return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
            setPixels(origPx, 0, w, 0, 0, w, h)
        }
    }
}
