package com.luminacam.app.processing

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import com.luminacam.app.model.NormalizedRect
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

data class CurvePoint(val x: Float, val y: Float)

enum class CurveChannel(val label: String) {
    RGB("RGB"),
    RED("R"),
    GREEN("G"),
    BLUE("B")
}

data class ToneCurves(
    val rgb: List<CurvePoint> = defaultPoints(),
    val red: List<CurvePoint> = defaultPoints(),
    val green: List<CurvePoint> = defaultPoints(),
    val blue: List<CurvePoint> = defaultPoints()
) {
    fun pointsFor(channel: CurveChannel): List<CurvePoint> = when (channel) {
        CurveChannel.RGB -> rgb
        CurveChannel.RED -> red
        CurveChannel.GREEN -> green
        CurveChannel.BLUE -> blue
    }

    fun withPoints(channel: CurveChannel, points: List<CurvePoint>): ToneCurves {
        val sorted = points.sortedBy { it.x.coerceIn(0f, 1f) }
        return when (channel) {
            CurveChannel.RGB -> copy(rgb = sorted)
            CurveChannel.RED -> copy(red = sorted)
            CurveChannel.GREEN -> copy(green = sorted)
            CurveChannel.BLUE -> copy(blue = sorted)
        }
    }

    companion object {
        fun defaultPoints(): List<CurvePoint> = listOf(CurvePoint(0f, 0f), CurvePoint(1f, 1f))
    }
}

data class HslSelectionParams(
    val enabled: Boolean = false,
    val targetHueDeg: Float = 0f,
    val rangeDeg: Float = 32f,
    val softnessDeg: Float = 18f,
    val hueShiftDeg: Float = 0f,
    val satShift: Float = 0f,
    val lumShift: Float = 0f
)

enum class LocalMaskType(val label: String) {
    NONE("Nenhuma"),
    RADIAL("Radial"),
    LINEAR("Gradiente"),
    BRUSH("Pincel")
}

data class BrushPoint(val x: Float, val y: Float, val radius: Float, val erase: Boolean = false)

data class LocalMaskParams(
    val type: LocalMaskType = LocalMaskType.NONE,
    val invert: Boolean = false,
    // Radial
    val centerX: Float = 0.5f,
    val centerY: Float = 0.5f,
    val radiusX: Float = 0.30f,
    val radiusY: Float = 0.30f,
    // Linear
    val lineY: Float = 0.5f,
    val angleDeg: Float = 0f,
    val extent: Float = 0.25f,
    val feather: Float = 0.25f,
    // Brush
    val brushSize: Float = 0.08f,
    val brushIntensity: Float = 0.8f,
    val brushPoints: List<BrushPoint> = emptyList(),
    // Local adjustments
    val exposure: Float = 0f,
    val contrast: Float = 0f,
    val temperature: Float = 0f,
    val saturation: Float = 0f,
    val shadows: Float = 0f
)

data class OpticalEffectsParams(
    val bloomIntensity: Float = 0f,
    val bloomRadius: Float = 0.4f,
    val glowIntensity: Float = 0f,
    val glowSoftness: Float = 0.5f,
    val halationIntensity: Float = 0f,
    val halationRadius: Float = 0.5f
)

data class ProEditorParams(
    // Luz
    val exposure: Float = 0f,
    val contrast: Float = 1f,
    val highlights: Float = 0f,
    val shadows: Float = 0f,
    val whites: Float = 0f,
    val blacks: Float = 0f,
    val brightness: Float = 0f,
    // Cor global: balanço de branco, matiz verde/magenta e saturação inteligente
    val temperature: Float = 0f,
    val tint: Float = 0f,
    val saturation: Float = 0f,
    val vibrance: Float = 0f,
    // Curvas
    val curves: ToneCurves = ToneCurves(),
    // HSL e conta-gotas
    val hsl: HslSelectionParams = HslSelectionParams(),
    // Máscaras locais
    val localMask: LocalMaskParams = LocalMaskParams(),
    // Efeitos ópticos
    val optical: OpticalEffectsParams = OpticalEffectsParams(),
    // Detalhes e óptica
    val sharpness: Float = 0f,
    val texture: Float = 0f,
    val noiseReduction: Float = 0f,
    val chromaticAberration: Float = 0f,
    val lensDistortion: Float = 0f,
    val vignette: Float = 0f,
    val filmGrain: Float = 0f,
    // Geometria
    val cropRect: NormalizedRect = NormalizedRect(0f, 0f, 1f, 1f),
    val rotationDegrees: Int = 0,
    val straightenDegrees: Float = 0f,
    val perspectiveH: Float = 0f,
    val perspectiveV: Float = 0f
)

/**
 * Histórico não destrutivo de edição (Desfazer / Refazer).
 */
class ProEditorHistory(initial: ProEditorParams = ProEditorParams()) {
    private val undoStack = ArrayDeque<ProEditorParams>()
    private val redoStack = ArrayDeque<ProEditorParams>()
    var current: ProEditorParams = initial
        private set

    val canUndo: Boolean get() = undoStack.isNotEmpty()
    val canRedo: Boolean get() = redoStack.isNotEmpty()
    val stepCount: Int get() = undoStack.size

    fun push(next: ProEditorParams) {
        if (next == current) return
        undoStack.addLast(current)
        if (undoStack.size > 40) undoStack.removeFirst()
        redoStack.clear()
        current = next
    }

    fun undo(): ProEditorParams {
        if (!canUndo) return current
        redoStack.addLast(current)
        current = undoStack.removeLast()
        return current
    }

    fun redo(): ProEditorParams {
        if (!canRedo) return current
        undoStack.addLast(current)
        current = redoStack.removeLast()
        return current
    }
}

/**
 * Motor não destrutivo do editor profissional de imagens do BR Camera.
 * Executa exatamente os mesmos parâmetros na prévia leve e na resolução original ao salvar.
 */
object ProEditorEngine {

    fun sampleHueAt(bitmap: Bitmap, normX: Float, normY: Float): Float {
        val x = (normX.coerceIn(0f, 1f) * (bitmap.width - 1)).roundToInt()
        val y = (normY.coerceIn(0f, 1f) * (bitmap.height - 1)).roundToInt()
        val hsv = FloatArray(3)
        Color.colorToHSV(bitmap.getPixel(x, y), hsv)
        return hsv[0]
    }

    fun render(source: Bitmap, params: ProEditorParams): Bitmap {
        var work = applyGeometry(source, params)
        val w = work.width
        val h = work.height
        val count = w * h
        val pixels = IntArray(count)
        work.getPixels(pixels, 0, w, 0, 0, w, h)

        val rgbLut = buildCurveLut(params.curves.rgb)
        val rLut = buildCurveLut(params.curves.red)
        val gLut = buildCurveLut(params.curves.green)
        val bLut = buildCurveLut(params.curves.blue)

        val expMul = 2f.pow(params.exposure.coerceIn(-2.5f, 2.5f))
        val brightOff = params.brightness.coerceIn(-0.4f, 0.4f)
        val contrast = params.contrast.coerceIn(0.4f, 1.8f)

        val hasLocal = params.localMask.type != LocalMaskType.NONE
        val hsv = FloatArray(3)

        for (y in 0 until h) {
            val ny = y.toFloat() / max(1, h - 1)
            val rowOff = y * w
            for (x in 0 until w) {
                val nx = x.toFloat() / max(1, w - 1)
                val idx = rowOff + x
                val p = pixels[idx]
                var r = ((p shr 16) and 0xFF) / 255f
                var g = ((p shr 8) and 0xFF) / 255f
                var b = (p and 0xFF) / 255f

                // Exposição, brilho e contraste
                r = (r * expMul + brightOff).coerceIn(0f, 1f)
                g = (g * expMul + brightOff).coerceIn(0f, 1f)
                b = (b * expMul + brightOff).coerceIn(0f, 1f)

                val luma = 0.299f * r + 0.587f * g + 0.114f * b
                val shW = (1f - luma).pow(2f)
                val hiW = luma.pow(2f)
                val toneOff = params.shadows * shW * 0.35f +
                    params.highlights * hiW * 0.35f +
                    params.blacks * shW * shW * 0.28f +
                    params.whites * hiW * hiW * 0.28f

                r = ((r + toneOff - 0.5f) * contrast + 0.5f).coerceIn(0f, 1f)
                g = ((g + toneOff - 0.5f) * contrast + 0.5f).coerceIn(0f, 1f)
                b = ((b + toneOff - 0.5f) * contrast + 0.5f).coerceIn(0f, 1f)

                // Balanço de branco e matiz global, com limites suaves para evitar clipping.
                val temp = params.temperature.coerceIn(-1f, 1f) * 0.12f
                val tint = params.tint.coerceIn(-1f, 1f) * 0.09f
                r = (r + temp - tint * 0.35f).coerceIn(0f, 1f)
                g = (g + tint).coerceIn(0f, 1f)
                b = (b - temp - tint * 0.35f).coerceIn(0f, 1f)

                // Saturação global + vibrance com proteção de cores já saturadas.
                if (params.saturation != 0f || params.vibrance != 0f) {
                    Color.RGBToHSV(
                        (r * 255f).roundToInt().coerceIn(0, 255),
                        (g * 255f).roundToInt().coerceIn(0, 255),
                        (b * 255f).roundToInt().coerceIn(0, 255),
                        hsv
                    )
                    val satBoost = params.saturation.coerceIn(-1f, 1f) +
                        params.vibrance.coerceIn(-1f, 1f) * (1f - hsv[1])
                    hsv[1] = (hsv[1] * (1f + satBoost)).coerceIn(0f, 1f)
                    val color = Color.HSVToColor(hsv)
                    r = ((color shr 16) and 0xFF) / 255f
                    g = ((color shr 8) and 0xFF) / 255f
                    b = (color and 0xFF) / 255f
                }

                // Curvas RGB + canais individuais
                r = rgbLut[rLut[(r * 255f).roundToInt().coerceIn(0, 255)]] / 255f
                g = rgbLut[gLut[(g * 255f).roundToInt().coerceIn(0, 255)]] / 255f
                b = rgbLut[bLut[(b * 255f).roundToInt().coerceIn(0, 255)]] / 255f

                // Ajuste seletivo HSL (conta-gotas)
                if (params.hsl.enabled) {
                    Color.RGBToHSV(
                        (r * 255f).roundToInt().coerceIn(0, 255),
                        (g * 255f).roundToInt().coerceIn(0, 255),
                        (b * 255f).roundToInt().coerceIn(0, 255),
                        hsv
                    )
                    val dHue = hueDistanceDeg(hsv[0], params.hsl.targetHueDeg)
                    val half = params.hsl.rangeDeg.coerceAtLeast(1f)
                    val soft = params.hsl.softnessDeg.coerceAtLeast(1f)
                    val mask = when {
                        dHue <= half -> 1f
                        dHue >= half + soft -> 0f
                        else -> 1f - (dHue - half) / soft
                    }
                    if (mask > 0.001f) {
                        hsv[0] = (hsv[0] + params.hsl.hueShiftDeg * mask + 360f) % 360f
                        hsv[1] = (hsv[1] + params.hsl.satShift * mask).coerceIn(0f, 1f)
                        hsv[2] = (hsv[2] + params.hsl.lumShift * mask).coerceIn(0f, 1f)
                        val c = Color.HSVToColor(hsv)
                        r = ((c shr 16) and 0xFF) / 255f
                        g = ((c shr 8) and 0xFF) / 255f
                        b = (c and 0xFF) / 255f
                    }
                }

                // Máscaras locais (Radial / Gradiente / Pincel)
                if (hasLocal) {
                    val m = evaluateMask(params.localMask, nx, ny)
                    if (m > 0.002f) {
                        val lm = params.localMask
                        val lExp = 2f.pow(lm.exposure * m)
                        r = (r * lExp + lm.temperature * 0.14f * m).coerceIn(0f, 1f)
                        g = (g * lExp).coerceIn(0f, 1f)
                        b = (b * lExp - lm.temperature * 0.14f * m).coerceIn(0f, 1f)
                        val lC = 1f + lm.contrast * 0.5f * m
                        r = ((r - 0.5f) * lC + 0.5f).coerceIn(0f, 1f)
                        g = ((g - 0.5f) * lC + 0.5f).coerceIn(0f, 1f)
                        b = ((b - 0.5f) * lC + 0.5f).coerceIn(0f, 1f)
                        val ll = 0.299f * r + 0.587f * g + 0.114f * b
                        val sLift = lm.shadows * (1f - ll).pow(1.8f) * 0.35f * m
                        val satM = (1f + lm.saturation * m).coerceIn(0f, 2f)
                        r = (ll + (r - ll) * satM + sLift).coerceIn(0f, 1f)
                        g = (ll + (g - ll) * satM + sLift).coerceIn(0f, 1f)
                        b = (ll + (b - ll) * satM + sLift).coerceIn(0f, 1f)
                    }
                }

                // Vinheta óptica
                if (params.vignette != 0f) {
                    val dx = nx - 0.5f
                    val dy = ny - 0.5f
                    val d = sqrt(dx * dx + dy * dy) / 0.7071f
                    val vf = (1f - params.vignette * d * d).coerceIn(0.35f, 1.35f)
                    r = (r * vf).coerceIn(0f, 1f)
                    g = (g * vf).coerceIn(0f, 1f)
                    b = (b * vf).coerceIn(0f, 1f)
                }

                // Grão fotográfico opcional (determinístico por coordenada)
                if (params.filmGrain > 0.01f) {
                    val n = (((x * 374761393 + y * 668265263) xor (x * y)) and 0xFF) / 255f - 0.5f
                    val gAmt = n * params.filmGrain * 0.14f
                    r = (r + gAmt).coerceIn(0f, 1f)
                    g = (g + gAmt).coerceIn(0f, 1f)
                    b = (b + gAmt).coerceIn(0f, 1f)
                }

                pixels[idx] = (0xFF shl 24) or
                    ((r * 255f).roundToInt() shl 16) or
                    ((g * 255f).roundToInt() shl 8) or
                    (b * 255f).roundToInt()
            }
        }

        work.setPixels(pixels, 0, w, 0, 0, w, h)

        // Efeitos ópticos (Bloom / Glow / Halation)
        if (params.optical.bloomIntensity > 0.01f ||
            params.optical.glowIntensity > 0.01f ||
            params.optical.halationIntensity > 0.01f
        ) {
            applyOpticalEffects(work, params.optical)
        }

        // Nitidez e textura leves
        if (params.sharpness > 0.02f || params.texture > 0.02f) {
            applyDetailPass(work, (params.sharpness * 0.45f + params.texture * 0.25f).coerceIn(0f, 0.7f))
        }

        return work
    }

    private fun applyGeometry(source: Bitmap, params: ProEditorParams): Bitmap {
        val c = params.cropRect.clamped()
        val sx = (c.left * source.width).roundToInt().coerceIn(0, source.width - 1)
        val sy = (c.top * source.height).roundToInt().coerceIn(0, source.height - 1)
        val cw = (c.width * source.width).roundToInt().coerceIn(1, source.width - sx)
        val ch = (c.height * source.height).roundToInt().coerceIn(1, source.height - sy)
        val cropped = Bitmap.createBitmap(source, sx, sy, cw, ch)

        val totalAngle = params.rotationDegrees + params.straightenDegrees
        if (abs(totalAngle) < 0.05f && abs(params.perspectiveH) < 0.01f && abs(params.perspectiveV) < 0.01f) {
            return cropped.copy(Bitmap.Config.ARGB_8888, true).also {
                if (cropped !== source && !cropped.isRecycled) cropped.recycle()
            }
        }

        val mat = Matrix().apply {
            postRotate(totalAngle, cw / 2f, ch / 2f)
            postSkew(params.perspectiveH * 0.2f, params.perspectiveV * 0.2f, cw / 2f, ch / 2f)
        }
        val out = Bitmap.createBitmap(cropped.width, cropped.height, Bitmap.Config.ARGB_8888)
        Canvas(out).drawBitmap(cropped, mat, Paint(Paint.FILTER_BITMAP_FLAG))
        if (cropped !== source && !cropped.isRecycled) cropped.recycle()
        return out
    }

    private fun evaluateMask(mask: LocalMaskParams, nx: Float, ny: Float): Float {
        val raw = when (mask.type) {
            LocalMaskType.NONE -> 0f
            LocalMaskType.RADIAL -> {
                val dx = (nx - mask.centerX) / mask.radiusX.coerceAtLeast(0.04f)
                val dy = (ny - mask.centerY) / mask.radiusY.coerceAtLeast(0.04f)
                val d = sqrt(dx * dx + dy * dy)
                val f = mask.feather.coerceIn(0.05f, 0.9f)
                (1f - ((d - (1f - f)) / f)).coerceIn(0f, 1f)
            }
            LocalMaskType.LINEAR -> {
                val rad = mask.angleDeg * PI.toFloat() / 180f
                val px = nx - 0.5f
                val py = ny - mask.lineY
                val signed = -px * sin(rad) + py * cos(rad)
                val ext = mask.extent.coerceAtLeast(0.05f)
                val f = mask.feather.coerceAtLeast(0.05f)
                (0.5f + signed / (ext + f)).coerceIn(0f, 1f)
            }
            LocalMaskType.BRUSH -> {
                var valM = 0f
                for (pt in mask.brushPoints) {
                    val dx = nx - pt.x
                    val dy = ny - pt.y
                    val d = sqrt(dx * dx + dy * dy)
                    val r = pt.radius.coerceAtLeast(0.02f)
                    if (d < r) {
                        val falloff = (1f - d / r).pow(1.4f) * mask.brushIntensity
                        valM = if (pt.erase) (valM - falloff).coerceAtLeast(0f) else max(valM, falloff)
                    }
                }
                valM.coerceIn(0f, 1f)
            }
        }
        return if (mask.invert) 1f - raw else raw
    }

    private fun applyOpticalEffects(bmp: Bitmap, opt: OpticalEffectsParams) {
        val w = bmp.width
        val h = bmp.height
        val count = w * h
        val px = IntArray(count)
        bmp.getPixels(px, 0, w, 0, 0, w, h)

        val smallW = max(16, w / 8)
        val smallH = max(16, h / 8)
        val glowSrc = Bitmap.createScaledBitmap(bmp, smallW, smallH, true)
        val gpx = IntArray(smallW * smallH)
        glowSrc.getPixels(gpx, 0, smallW, 0, 0, smallW, smallH)

        // Limiar suave para isolar altas luzes no Bloom/Halation
        for (i in gpx.indices) {
            val p = gpx[i]
            val r = ((p shr 16) and 0xFF) / 255f
            val g = ((p shr 8) and 0xFF) / 255f
            val b = (p and 0xFF) / 255f
            val l = 0.299f * r + 0.587f * g + 0.114f * b
            val hi = ((l - 0.58f) / 0.42f).coerceIn(0f, 1f)
            val nr = (r * hi * 255f).roundToInt().coerceIn(0, 255)
            val ng = (g * hi * 255f).roundToInt().coerceIn(0, 255)
            val nb = (b * hi * 255f).roundToInt().coerceIn(0, 255)
            gpx[i] = (0xFF shl 24) or (nr shl 16) or (ng shl 8) or nb
        }
        glowSrc.setPixels(gpx, 0, smallW, 0, 0, smallW, smallH)
        val upscaled = Bitmap.createScaledBitmap(glowSrc, w, h, true)
        glowSrc.recycle()
        val upPx = IntArray(count)
        upscaled.getPixels(upPx, 0, w, 0, 0, w, h)
        upscaled.recycle()

        val bloomAmt = opt.bloomIntensity * 0.45f
        val glowAmt = opt.glowIntensity * 0.25f
        val halAmt = opt.halationIntensity * 0.42f

        for (i in 0 until count) {
            val p = px[i]
            val gp = upPx[i]
            var r = ((p shr 16) and 0xFF) / 255f
            var g = ((p shr 8) and 0xFF) / 255f
            var b = (p and 0xFF) / 255f
            val gr = ((gp shr 16) and 0xFF) / 255f
            val gg = ((gp shr 8) and 0xFF) / 255f
            val gb = (gp and 0xFF) / 255f

            r = (r + gr * (bloomAmt + glowAmt) + gr * halAmt).coerceIn(0f, 1f)
            g = (g + gg * (bloomAmt + glowAmt) + gg * halAmt * 0.25f).coerceIn(0f, 1f)
            b = (b + gb * (bloomAmt + glowAmt)).coerceIn(0f, 1f)

            px[i] = (0xFF shl 24) or
                ((r * 255f).roundToInt() shl 16) or
                ((g * 255f).roundToInt() shl 8) or
                (b * 255f).roundToInt()
        }
        bmp.setPixels(px, 0, w, 0, 0, w, h)
    }

    private fun applyDetailPass(bmp: Bitmap, amount: Float) {
        val w = bmp.width
        val h = bmp.height
        if (w < 6 || h < 6) return
        val src = IntArray(w * h)
        val out = IntArray(w * h)
        bmp.getPixels(src, 0, w, 0, 0, w, h)
        src.copyInto(out)
        for (y in 1 until h - 1) {
            val row = y * w
            for (x in 1 until w - 1) {
                val i = row + x
                val c = src[i]
                val l = src[i - 1]; val r = src[i + 1]; val u = src[i - w]; val d = src[i + w]
                val rc = (c shr 16) and 0xFF; val gc = (c shr 8) and 0xFF; val bc = c and 0xFF
                val rb = (((l shr 16) and 0xFF) + ((r shr 16) and 0xFF) + ((u shr 16) and 0xFF) + ((d shr 16) and 0xFF)) * 0.25f
                val gb = (((l shr 8) and 0xFF) + ((r shr 8) and 0xFF) + ((u shr 8) and 0xFF) + ((d shr 8) and 0xFF)) * 0.25f
                val bb = ((l and 0xFF) + (r and 0xFF) + (u and 0xFF) + (d and 0xFF)) * 0.25f
                val rn = (rc + (rc - rb) * amount).roundToInt().coerceIn(0, 255)
                val gn = (gc + (gc - gb) * amount).roundToInt().coerceIn(0, 255)
                val bn = (bc + (bc - bb) * amount).roundToInt().coerceIn(0, 255)
                out[i] = (0xFF shl 24) or (rn shl 16) or (gn shl 8) or bn
            }
        }
        bmp.setPixels(out, 0, w, 0, 0, w, h)
    }

    private fun buildCurveLut(points: List<CurvePoint>): IntArray {
        val sorted = if (points.size >= 2) points.sortedBy { it.x } else ToneCurves.defaultPoints()
        val lut = IntArray(256)
        for (i in 0..255) {
            val x = i / 255f
            val p1 = sorted.lastOrNull { it.x <= x } ?: sorted.first()
            val p2 = sorted.firstOrNull { it.x >= x } ?: sorted.last()
            val y = if (p2.x - p1.x <= 0.0001f) {
                p1.y
            } else {
                val t = (x - p1.x) / (p2.x - p1.x)
                p1.y + (p2.y - p1.y) * t
            }
            lut[i] = (y.coerceIn(0f, 1f) * 255f).roundToInt()
        }
        return lut
    }

    private fun hueDistanceDeg(a: Float, b: Float): Float {
        val diff = abs(a - b) % 360f
        return min(diff, 360f - diff)
    }
}
