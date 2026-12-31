package com.luminacam.app.processing

import android.content.Context
import android.graphics.Bitmap
import com.luminacam.app.ai.DetectedSceneCategory
import com.luminacam.app.ai.ModelInstallState
import com.luminacam.app.ai.NeuralModelManager
import com.luminacam.app.ai.NeuralModelSpec
import com.luminacam.app.ai.OnDeviceAiEngine
import kotlinx.coroutines.ensureActive
import org.opencv.android.Utils
import org.opencv.core.Mat
import org.opencv.imgproc.Imgproc
import org.opencv.photo.Photo
import kotlin.coroutines.coroutineContext
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt

data class AdvancedProcessResult(
    val bitmap: Bitmap,
    val nativeWidth: Int,
    val nativeHeight: Int,
    val outputWidth: Int,
    val outputHeight: Int,
    val usedNeuralModel: Boolean,
    val usedInterpolationOnly: Boolean,
    val summaryLabel: String
)

/**
 * Motor avançado de fotografia computacional do LuminaCam:
 * - Prioriza QUALIDADE FOTOGRÁFICA e RESOLUÇÃO FINAL (até 4608 px).
 * - Fusão multi-quadro MTB + ECC Euclidean com anti-ghosting contínuo.
 * - HDR Scape real inspirado no Snapseed (CIE Lab multi-escala).
 * - Super-resolução neural exclusiva via Real-ESRGAN-x4plus (ONNX Runtime) quando instalado,
 *   com fallback honesto Lanczos-4.
 * - Otimização óptica de cena e desfoque de retrato óptico suave (sem MobileNetV4 / MediaPipe).
 */
object AdvancedCompPhotoEngine {

    private const val MAX_SAFE_DIM = 4608

    suspend fun process(
        context: Context,
        frames: List<Bitmap>,
        config: AdvancedCompPhotoConfig,
        zoomRatio: Float = 1.0f,
        onProgress: (String) -> Unit = {},
        autoDownloadAuthorized: Boolean = false
    ): AdvancedProcessResult {
        val ref = frames[0]
        val nativeW = ref.width
        val nativeH = ref.height
        val tags = mutableListOf<String>()
        var usedNeural = false
        var usedInterpolationOnly = false

        coroutineContext.ensureActive()
        val hasCv = OpenCvComputationalEngine.ensureInitialized()
        val meanLuma = estimateMeanLuma(ref)
        val isDarkScene = meanLuma < 74f

        // 1. Seleção do quadro mais nítido da sequência
        val bestIdx = BestFrameSelector.selectBestIndex(frames)
        val bestRef = frames[bestIdx]
        val orderedFrames = if (bestIdx == 0) frames else listOf(bestRef) + frames.filterIndexed { i, _ -> i != bestIdx }

        // 2. Fusão multi-quadro de alta qualidade (ECC Euclidean + anti-ghosting contínuo)
        var working: Bitmap = when {
            config.aiLowLightEnabled && isDarkScene && orderedFrames.size >= 2 -> {
                onProgress("Fundindo quadros noturnos em alta qualidade...")
                tags.add("Noite-Fusão")
                ComputationalModules.processNightSight(orderedFrames, 0.85f)
            }
            (config.aiSuperResEnabled || config.burstFusionEnabled) && orderedFrames.size >= 2 && hasCv -> {
                onProgress("Alinhando e fundindo quadros sub-pixel...")
                val sr = OpenCvComputationalEngine.superResolveBurstSubPixel(
                    frames = orderedFrames,
                    zoomRatio = maxOf(zoomRatio, if (config.aiSuperResEnabled) 1.5f else 1.0f),
                    extraMultiplier = if (config.aiSuperResEnabled) config.extraResolutionMultiplier else 1.0f
                )
                if (sr != null) {
                    tags.add("Fusão-ECC")
                    sr
                } else {
                    selectAndFuseBestBurst(orderedFrames, align = true)
                }
            }
            config.burstFusionEnabled && orderedFrames.size >= 2 -> {
                onProgress("Fundindo melhores quadros...")
                tags.add("Fusão")
                selectAndFuseBestBurst(orderedFrames, align = hasCv)
            }
            else -> bestRef.copy(Bitmap.Config.ARGB_8888, true)
        }

        // 3. Análise de qualidade e balanço de branco conservador (preserva golden hour)
        val quality = CaptureQualityDetector.analyze(working, zoomRatio)
        SmartWhiteBalanceAnalyzer.applyConservativeBalance(working)

        coroutineContext.ensureActive()

        // 4. Otimização óptica de cena (métricas clássicas, sem MobileNetV4)
        var detectedCategory = DetectedSceneCategory.GENERAL
        if (config.aiSceneRecognitionEnabled) {
            onProgress("Otimizando cena (métricas ópticas)...")
            val stats = measureSceneColorMetrics(working)
            detectedCategory = OnDeviceAiEngine.classifyFromMetrics(
                averageLuma = stats.meanLuma,
                blueSkyRatio = stats.blueSkyRatio,
                greenRatio = stats.greenRatio,
                topLuma = stats.topLuma,
                bottomLuma = stats.bottomLuma
            )
            if (detectedCategory != DetectedSceneCategory.GENERAL) {
                OnDeviceAiEngine.applySceneAdjustments(working, detectedCategory)
                tags.add("Cena:${detectedCategory.label}")
            }
        }

        coroutineContext.ensureActive()

        // 5. Recuperação noturna clássica quando apenas 1 quadro foi capturado
        if (config.aiLowLightEnabled && isDarkScene && orderedFrames.size < 2) {
            onProgress("Recuperando iluminação noturna...")
            val lifted = ComputationalModules.processNightSight(listOf(working), 0.72f)
            if (!working.isRecycled) working.recycle()
            working = lifted
            tags.add("Noite(OpenCV)")
        }

        // 6. Deblur conservador quando tremido real é detectado
        if (quality.needsMotionDeblur) {
            onProgress("Recuperando nitidez de movimento...")
            ConservativeDeblurFallback.applyMild(working)
            tags.add("Deblur")
        }

        coroutineContext.ensureActive()

        // 7. Redução de ruído preservando texturas (stronger chroma, gentle luma)
        if (config.aiDenoisingEnabled || detectedCategory == DetectedSceneCategory.NIGHT || detectedCategory == DetectedSceneCategory.INDOOR) {
            onProgress("Reduzindo ruído preservando detalhes...")
            val lowBoost = if (isDarkScene) 0.58f else 0.34f
            val applied = if (hasCv && isDarkScene && maxOf(working.width, working.height) <= 2800) {
                applyFastNlMeansDenoising(working, lowBoost)
            } else {
                OpenCvComputationalEngine.denoiseYCrCb(
                    bitmap = working,
                    lumaStrength = (lowBoost * 0.50f).coerceIn(0f, 0.72f),
                    chromaStrength = (lowBoost * 0.85f).coerceIn(0f, 0.90f)
                )
            }
            if (applied) tags.add("Denoise")
        }

        coroutineContext.ensureActive()

        // 8. HDR Scape inspirado no Snapseed (em resolução nativa completa!)
        if (config.hdrScapeEnabled) {
            onProgress("Aplicando HDR Scape (tone mapping local)...")
            val hdrApplied = SnapseedHdrEngine.applyInPlace(working, config.toHdrScapeParams())
            if (hdrApplied) tags.add("HDR-Scape")
        }

        coroutineContext.ensureActive()

        // 9. Super-resolução neural exclusiva: Real-ESRGAN-x4plus (ONNX)
        if (config.aiSuperResEnabled && (zoomRatio >= 1.5f || config.extraResolutionMultiplier > 1.05f)) {
            onProgress("Super-resolução: verificando modelo Real-ESRGAN...")
            val srStatus = NeuralModelManager.ensureModelAvailable(
                context = context,
                spec = NeuralModelSpec.REAL_ESRGAN_X4PLUS,
                onProgress = { progress ->
                    val pct = if (progress.fraction >= 0f) " ${(progress.fraction * 100).toInt()}%" else ""
                    onProgress("Baixando Real-ESRGAN:$pct")
                },
                autoAuthorized = autoDownloadAuthorized,
                requireWifi = false
            )
            val neuralSr = if (srStatus.installState == ModelInstallState.INSTALLED_READY) {
                onProgress("Super-resolução neural (Real-ESRGAN)...")
                NeuralModelManager.runRealEsrganX4PlusTiled(
                    context = context,
                    source = working,
                    onProgress = { progress ->
                        onProgress("Real-ESRGAN: ${(progress * 100f).toInt()}%")
                    }
                )
            } else {
                null
            }

            if (neuralSr != null) {
                onProgress("Refinando detalhes da super-resolução...")
                // Nunca entrega resolução inferior à imagem original
                val output = if (neuralSr.width < working.width || neuralSr.height < working.height) {
                    Bitmap.createScaledBitmap(neuralSr, working.width, working.height, true).also {
                        if (!neuralSr.isRecycled) neuralSr.recycle()
                    }
                } else {
                    neuralSr
                }
                if (!working.isRecycled) working.recycle()
                working = output
                usedNeural = true
                tags.add("Real-ESRGAN(ONNX)")
            } else if (maxOf(working.width, working.height) < MAX_SAFE_DIM) {
                onProgress("Ampliando em alta precisão (Lanczos-4)...")
                val requestedMult = maxOf(
                    config.extraResolutionMultiplier.coerceIn(1.0f, 2.2f),
                    if (zoomRatio >= 1.5f) 1.35f else 1.0f
                )
                val targetMax = (maxOf(working.width, working.height) * requestedMult)
                    .roundToInt()
                    .coerceIn(maxOf(working.width, working.height), MAX_SAFE_DIM)
                val up = OpenCvComputationalEngine.upscaleLanczos4(working, targetMax)
                if (up != null) {
                    if (up !== working && !working.isRecycled) working.recycle()
                    working = up
                    usedInterpolationOnly = true
                    tags.add("Lanczos4")
                }
            }
        }

        coroutineContext.ensureActive()

        // 10. Desfoque óptico suave de retrato (fallback clássico, sem MediaPipe removido)
        if (config.aiPortraitSegEnabled && config.portraitBlurStrength > 0.03f) {
            onProgress("Aplicando desfoque óptico suave...")
            val bokeh = OnDeviceAiEngine.applyOpticalPortraitBokeh(working, config.portraitBlurStrength)
            if (bokeh != null) {
                if (!working.isRecycled) working.recycle()
                working = bokeh
                tags.add("Bokeh-Óptico")
            }
        }

        coroutineContext.ensureActive()

        // 11. Nitidez adaptativa anti-halo
        if (config.adaptiveSharpeningEnabled || detectedCategory.sharpnessDelta > 0.05f) {
            val sharpAmount = if (config.adaptiveSharpeningEnabled) 0.42f else 0.25f
            applyAdaptiveSharpening(working, sharpAmount)
            tags.add("Nitidez")
        }

        // 12. Correção óptica de vinheta
        if (config.lensCorrectionEnabled) {
            ComputationalModules.applyLensVignetteCorrection(working, 0.24f)
            tags.add("Lente")
        }

        // 13. Estilo fotográfico
        if (config.photographicStyle != PhotographicStyle.NATURAL) {
            onProgress("Aplicando estilo ${config.photographicStyle.label}...")
            config.photographicStyle.applyToBitmap(working, config.styleIntensity)
            tags.add(config.photographicStyle.label)
        }

        onProgress("Salvando em qualidade máxima...")
        val summary = if (tags.isEmpty()) "Nativo" else tags.joinToString(" + ")
        return AdvancedProcessResult(
            bitmap = working,
            nativeWidth = nativeW,
            nativeHeight = nativeH,
            outputWidth = working.width,
            outputHeight = working.height,
            usedNeuralModel = usedNeural,
            usedInterpolationOnly = usedInterpolationOnly,
            summaryLabel = summary
        )
    }

    private data class SceneColorStats(
        val meanLuma: Float,
        val topLuma: Float,
        val bottomLuma: Float,
        val blueSkyRatio: Float,
        val greenRatio: Float
    )

    private fun measureSceneColorMetrics(bmp: Bitmap): SceneColorStats {
        val w = bmp.width
        val h = bmp.height
        val step = (maxOf(w, h) / 64).coerceAtLeast(1)
        val topBound = h / 3
        val botBound = (h * 2) / 3
        var sumAll = 0.0
        var nAll = 0
        var sumTop = 0.0
        var nTop = 0
        var sumBot = 0.0
        var nBot = 0
        var skyHits = 0
        var greenHits = 0

        var y = 0
        while (y < h) {
            var x = 0
            while (x < w) {
                val p = bmp.getPixel(x, y)
                val r = (p shr 16) and 0xFF
                val g = (p shr 8) and 0xFF
                val b = p and 0xFF
                val luma = 0.299 * r + 0.587 * g + 0.114 * b
                sumAll += luma
                nAll++
                if (y < topBound) {
                    sumTop += luma
                    nTop++
                    if (b > r + 24 && b > g + 6 && luma > 95) skyHits++
                } else if (y > botBound) {
                    sumBot += luma
                    nBot++
                }
                if (g > r + 14 && g > b + 14 && luma > 40) greenHits++
                x += step
            }
            y += step
        }
        val denomAll = nAll.coerceAtLeast(1).toFloat()
        val denomTop = nTop.coerceAtLeast(1).toFloat()
        return SceneColorStats(
            meanLuma = (sumAll / denomAll).toFloat(),
            topLuma = (sumTop / denomTop).toFloat(),
            bottomLuma = (sumBot / nBot.coerceAtLeast(1)).toFloat(),
            blueSkyRatio = skyHits / denomTop,
            greenRatio = greenHits / denomAll
        )
    }

    private fun alignFramesMtb(frames: List<Bitmap>): List<Bitmap> {
        OpenCvComputationalEngine.alignBurstWithMtb(frames)?.let { return it }
        return frames
    }

    private fun selectAndFuseBestBurst(frames: List<Bitmap>, align: Boolean): Bitmap {
        val ranked = frames.sortedByDescending { computeLaplacianVariance(it) }
        val keepCount = (ranked.size * 0.75f).roundToInt().coerceIn(2, ranked.size)
        val best = ranked.take(keepCount)
        val aligned = if (align) alignFramesMtb(best) else best

        val ref = aligned[0]
        val w = ref.width
        val h = ref.height
        val count = w * h
        val accR = FloatArray(count)
        val accG = FloatArray(count)
        val accB = FloatArray(count)
        val accW = FloatArray(count)

        val refPx = IntArray(count)
        ref.getPixels(refPx, 0, w, 0, 0, w, h)
        for (i in 0 until count) {
            val p = refPx[i]
            accR[i] = ((p shr 16) and 0xFF) * 1.5f
            accG[i] = ((p shr 8) and 0xFF) * 1.5f
            accB[i] = (p and 0xFF) * 1.5f
            accW[i] = 1.5f
        }

        val px = IntArray(count)
        for (idx in 1 until aligned.size) {
            val b = aligned[idx]
            val norm = if (b.width == w && b.height == h) b
            else Bitmap.createScaledBitmap(b, w, h, true)
            norm.getPixels(px, 0, w, 0, 0, w, h)
            if (norm !== b) norm.recycle()

            for (i in 0 until count) {
                val rp = refPx[i]
                val cp = px[i]
                val dr = abs(((cp shr 16) and 0xFF) - ((rp shr 16) and 0xFF))
                val dg = abs(((cp shr 8) and 0xFF) - ((rp shr 8) and 0xFF))
                val db = abs((cp and 0xFF) - (rp and 0xFF))
                val diff = (dr + dg + db) / 3f
                // Deghosting contínuo suave (gaussiano)
                val wgt = exp(-(diff * diff) / (2f * 22f * 22f)).coerceIn(0.03f, 1.0f)
                accR[i] += ((cp shr 16) and 0xFF) * wgt
                accG[i] += ((cp shr 8) and 0xFF) * wgt
                accB[i] += (cp and 0xFF) * wgt
                accW[i] += wgt
            }
        }

        if (aligned !== best) {
            aligned.forEach { if (!frames.contains(it) && !it.isRecycled) it.recycle() }
        }

        val outPx = IntArray(count)
        for (i in 0 until count) {
            val inv = 1f / accW[i].coerceAtLeast(0.01f)
            val r = (accR[i] * inv).roundToInt().coerceIn(0, 255)
            val g = (accG[i] * inv).roundToInt().coerceIn(0, 255)
            val b = (accB[i] * inv).roundToInt().coerceIn(0, 255)
            outPx[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }

        return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
            setPixels(outPx, 0, w, 0, 0, w, h)
        }
    }

    private fun applyFastNlMeansDenoising(bitmap: Bitmap, strength: Float): Boolean {
        val rgba = Mat()
        val rgb = Mat()
        val dst = Mat()
        return try {
            Utils.bitmapToMat(bitmap, rgba)
            Imgproc.cvtColor(rgba, rgb, Imgproc.COLOR_RGBA2RGB)
            val hLuma = (2.8f + strength * 5.2f)
            val hColor = (4.2f + strength * 7.2f)
            Photo.fastNlMeansDenoisingColored(rgb, dst, hLuma, hColor, 5, 13)
            Imgproc.cvtColor(dst, rgba, Imgproc.COLOR_RGB2RGBA)
            Utils.matToBitmap(rgba, bitmap)
            true
        } catch (_: Throwable) {
            false
        } finally {
            runCatching { rgba.release() }
            runCatching { rgb.release() }
            runCatching { dst.release() }
        }
    }

    private fun applyAdaptiveSharpening(bitmap: Bitmap, intensity: Float) {
        if (intensity <= 0.03f) return
        val w = bitmap.width
        val h = bitmap.height
        val count = w * h
        val pixels = IntArray(count)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)

        val luma = FloatArray(count)
        for (i in 0 until count) {
            val p = pixels[i]
            luma[i] = 0.299f * ((p shr 16) and 0xFF) + 0.587f * ((p shr 8) and 0xFF) + 0.114f * (p and 0xFF)
        }

        val tmp = FloatArray(count)
        val blur = FloatArray(count)
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                val xm = (x - 1).coerceAtLeast(0)
                val xp = (x + 1).coerceAtMost(w - 1)
                tmp[row + x] = (luma[row + xm] + 2f * luma[row + x] + luma[row + xp]) * 0.25f
            }
        }
        for (y in 0 until h) {
            val ym = (y - 1).coerceAtLeast(0) * w
            val y0 = y * w
            val yp = (y + 1).coerceAtMost(h - 1) * w
            for (x in 0 until w) {
                blur[y0 + x] = (tmp[ym + x] + 2f * tmp[y0 + x] + tmp[yp + x]) * 0.25f
            }
        }

        val noiseThreshold = 3.0f
        val haloCap = 22f
        val gain = 0.40f + intensity * 1.05f

        for (i in 0 until count) {
            val diff = luma[i] - blur[i]
            val ad = abs(diff)
            if (ad <= noiseThreshold) continue
            // Suaviza em áreas muito escuras para não amplificar ruído ISO
            val snrMask = ((luma[i] - 12f) / 48f).coerceIn(0.25f, 1.0f)
            val sign = if (diff >= 0f) 1f else -1f
            val gated = sign * (ad - noiseThreshold).coerceAtMost(haloCap)
            val delta = (gated * gain * snrMask).roundToInt()
            if (delta == 0) continue

            val p = pixels[i]
            val r = (((p shr 16) and 0xFF) + delta).coerceIn(0, 255)
            val g = (((p shr 8) and 0xFF) + delta).coerceIn(0, 255)
            val b = ((p and 0xFF) + delta).coerceIn(0, 255)
            pixels[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
        bitmap.setPixels(pixels, 0, w, 0, 0, w, h)
    }

    private fun computeLaplacianVariance(bmp: Bitmap): Double {
        val step = (maxOf(bmp.width, bmp.height) / 160).coerceAtLeast(1)
        val w = bmp.width
        val h = bmp.height
        var sum = 0.0
        var n = 0
        var y = step
        while (y < h - step) {
            var x = step
            while (x < w - step) {
                val c = bmp.getPixel(x, y)
                val r = bmp.getPixel(x + step, y)
                val d = bmp.getPixel(x, y + step)
                val lc = 0.299 * ((c shr 16) and 0xFF) + 0.587 * ((c shr 8) and 0xFF) + 0.114 * (c and 0xFF)
                val lr = 0.299 * ((r shr 16) and 0xFF) + 0.587 * ((r shr 8) and 0xFF) + 0.114 * (r and 0xFF)
                val ld = 0.299 * ((d shr 16) and 0xFF) + 0.587 * ((d shr 8) and 0xFF) + 0.114 * (d and 0xFF)
                val gx = lr - lc
                val gy = ld - lc
                sum += gx * gx + gy * gy
                n++
                x += step
            }
            y += step
        }
        return if (n > 0) sum / n else 0.0
    }

    private fun estimateMeanLuma(bmp: Bitmap): Float {
        val step = (maxOf(bmp.width, bmp.height) / 64).coerceAtLeast(1)
        var sum = 0.0
        var n = 0
        var y = 0
        while (y < bmp.height) {
            var x = 0
            while (x < bmp.width) {
                val p = bmp.getPixel(x, y)
                sum += 0.299 * ((p shr 16) and 0xFF) + 0.587 * ((p shr 8) and 0xFF) + 0.114 * (p and 0xFF)
                n++
                x += step
            }
            y += step
        }
        return if (n > 0) (sum / n).toFloat() else 128f
    }
}
