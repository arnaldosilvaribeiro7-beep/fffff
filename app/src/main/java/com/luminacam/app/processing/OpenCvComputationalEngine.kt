package com.luminacam.app.processing

import android.graphics.Bitmap
import org.opencv.android.OpenCVLoader
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.core.TermCriteria
import org.opencv.imgproc.Imgproc
import org.opencv.photo.Photo
import org.opencv.video.Video
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Motor computacional OpenCV 4.9.0 focado em QUALIDADE FOTOGRÁFICA e RESOLUÇÃO MÁXIMA:
 * - Alinhamento MTB + ECC Euclidean (corrige translação sub-pixel e leve rotação de mão)
 * - Fusão multi-quadro com mapa contínuo de anti-ghosting (reduz fantasmas e borrões)
 * - Reconstrução Lanczos-4 uniforme em todos os quadros (preserva micro-texturas)
 * - Denoise YCrCb preservando bordas (bilateral calibrado + suavização cromática seletiva)
 */
object OpenCvComputationalEngine {

    @Volatile
    private var initialized = false

    fun ensureInitialized(): Boolean {
        if (initialized) return true
        return runCatching {
            initialized = OpenCVLoader.initLocal()
            initialized
        }.getOrDefault(false)
    }

    /**
     * Alinha quadros de rajada handheld usando Median Threshold Bitmap (MTB),
     * robusto a diferenças de exposição entre capturas.
     */
    fun alignBurstWithMtb(frames: List<Bitmap>): List<Bitmap>? {
        if (frames.size < 2 || !ensureInitialized()) return null
        val srcMats = mutableListOf<Mat>()
        val dstMats = mutableListOf<Mat>()
        return try {
            val w = frames[0].width
            val h = frames[0].height
            for (bmp in frames) {
                val m = Mat()
                val sourceBmp = if (bmp.width == w && bmp.height == h) bmp
                else Bitmap.createScaledBitmap(bmp, w, h, true)
                Utils.bitmapToMat(sourceBmp, m)
                if (sourceBmp !== bmp) sourceBmp.recycle()

                val rgb = Mat()
                Imgproc.cvtColor(m, rgb, Imgproc.COLOR_RGBA2RGB)
                m.release()
                srcMats.add(rgb)
                dstMats.add(Mat())
            }

            val alignMtb = Photo.createAlignMTB()
            alignMtb.process(srcMats, dstMats)

            val outBitmaps = mutableListOf<Bitmap>()
            for (aligned in dstMats) {
                val rgba = Mat()
                Imgproc.cvtColor(aligned, rgba, Imgproc.COLOR_RGB2RGBA)
                val outBmp = Bitmap.createBitmap(rgba.cols(), rgba.rows(), Bitmap.Config.ARGB_8888)
                Utils.matToBitmap(rgba, outBmp)
                rgba.release()
                outBitmaps.add(outBmp)
            }
            outBitmaps
        } catch (_: Throwable) {
            null
        } finally {
            srcMats.forEach { runCatching { it.release() } }
            dstMats.forEach { runCatching { it.release() } }
        }
    }

    /**
     * Ampliação Lanczos-4 de alta precisão (nunca reduz a imagem).
     */
    fun upscaleLanczos4(source: Bitmap, targetMaxDim: Int): Bitmap? {
        if (!ensureInitialized()) return null
        val maxSide = maxOf(source.width, source.height)
        if (maxSide >= targetMaxDim) return null
        val scale = targetMaxDim.toFloat() / maxSide.toFloat()
        if (scale <= 1.03f) return null

        val newW = (source.width * scale).roundToInt().coerceAtLeast(source.width)
        val newH = (source.height * scale).roundToInt().coerceAtLeast(source.height)

        val srcMat = Mat()
        val dstMat = Mat()
        return try {
            Utils.bitmapToMat(source, srcMat)
            Imgproc.resize(srcMat, dstMat, Size(newW.toDouble(), newH.toDouble()), 0.0, 0.0, Imgproc.INTER_LANCZOS4)
            val out = Bitmap.createBitmap(newW, newH, Bitmap.Config.ARGB_8888)
            Utils.matToBitmap(dstMat, out)
            out
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { srcMat.release() }
            runCatching { dstMat.release() }
        }
    }

    /**
     * Redução de ruído YCrCb preservando texturas finas:
     * - Canal Y: bilateral suave para limpar granulação em áreas planas sem borrar cabelo/folhagem.
     * - Canais Cr/Cb: suavização gaussiana seletiva para eliminar manchas cromáticas.
     */
    fun denoiseYCrCb(bitmap: Bitmap, lumaStrength: Float, chromaStrength: Float): Boolean {
        if (!ensureInitialized()) return false
        if (lumaStrength <= 0.04f && chromaStrength <= 0.04f) return true

        val rgba = Mat()
        val rgb = Mat()
        val ycrcb = Mat()
        val channels = ArrayList<Mat>(3)
        val yFiltered = Mat()
        val merged = Mat()
        val outRgb = Mat()

        return try {
            Utils.bitmapToMat(bitmap, rgba)
            Imgproc.cvtColor(rgba, rgb, Imgproc.COLOR_RGBA2RGB)
            Imgproc.cvtColor(rgb, ycrcb, Imgproc.COLOR_RGB2YCrCb)
            Core.split(ycrcb, channels)

            if (channels.size == 3) {
                if (lumaStrength > 0.04f) {
                    val sigmaColor = 8.0 + lumaStrength * 22.0
                    val sigmaSpace = 3.5 + lumaStrength * 4.5
                    Imgproc.bilateralFilter(channels[0], yFiltered, 5, sigmaColor, sigmaSpace)
                    // Mistura parcial para preservar micro-texturas reais
                    val blend = (lumaStrength * 0.85).coerceIn(0.1, 0.9)
                    Core.addWeighted(channels[0], 1.0 - blend, yFiltered, blend, 0.0, channels[0])
                }

                if (chromaStrength > 0.04f) {
                    val kSize = if (chromaStrength > 0.55f) 5.0 else 3.0
                    val crBlur = Mat()
                    val cbBlur = Mat()
                    Imgproc.GaussianBlur(channels[1], crBlur, Size(kSize, kSize), 0.0)
                    Imgproc.GaussianBlur(channels[2], cbBlur, Size(kSize, kSize), 0.0)
                    Core.addWeighted(channels[1], 1.0 - chromaStrength, crBlur, chromaStrength.toDouble(), 0.0, channels[1])
                    Core.addWeighted(channels[2], 1.0 - chromaStrength, cbBlur, chromaStrength.toDouble(), 0.0, channels[2])
                    crBlur.release()
                    cbBlur.release()
                }

                Core.merge(channels, merged)
                Imgproc.cvtColor(merged, outRgb, Imgproc.COLOR_YCrCb2RGB)
                Imgproc.cvtColor(outRgb, rgba, Imgproc.COLOR_RGB2RGBA)
                Utils.matToBitmap(rgba, bitmap)
                true
            } else {
                false
            }
        } catch (_: Throwable) {
            false
        } finally {
            runCatching { rgba.release() }
            runCatching { rgb.release() }
            runCatching { ycrcb.release() }
            channels.forEach { runCatching { it.release() } }
            runCatching { yFiltered.release() }
            runCatching { merged.release() }
            runCatching { outRgb.release() }
        }
    }

    /**
     * Super-Resolução e Fusão Multi-Quadro Sub-Pixel de Alta Qualidade:
     * 1. Estima deslocamento + pequena rotação da mão via ECC Euclidean (fallback para Translation).
     * 2. Reprojeta TODOS os quadros com Lanczos-4 sobre a grade final (até 4608 px).
     * 3. Aplica anti-ghosting contínuo e suavizado para rejeitar movimento sem gerar artefatos de ruído.
     */
    fun superResolveBurstSubPixel(
        frames: List<Bitmap>,
        zoomRatio: Float,
        extraMultiplier: Float = 1.0f
    ): Bitmap? {
        if (frames.size < 2 || !ensureInitialized()) return null

        val refBmp = frames[0]
        val srcW = refBmp.width
        val srcH = refBmp.height
        if (srcW < 32 || srcH < 32) return null

        val maxSide = maxOf(srcW, srcH)
        val baseDesired = when {
            zoomRatio >= 4.0f -> 1.85f
            zoomRatio >= 2.0f -> 1.55f
            else -> 1.25f
        }
        val desiredScale = (baseDesired * extraMultiplier.coerceIn(1.0f, 2.5f)).coerceIn(1.0f, 2.2f)
        val maxTargetDim = 4608
        val targetMax = (maxSide * desiredScale).roundToInt().coerceIn(maxSide, maxTargetDim)
        val scale = (targetMax.toFloat() / maxSide.toFloat()).coerceAtLeast(1.0f)
        val dstW = (srcW * scale).roundToInt().coerceAtLeast(srcW)
        val dstH = (srcH * scale).roundToInt().coerceAtLeast(srcH)

        // Resolução maior para alinhamento sub-pixel mais preciso (priorizando qualidade!)
        val eccMax = 640f
        val eccScale = (eccMax / maxSide.toFloat()).coerceAtMost(1f)
        val eccW = (srcW * eccScale).roundToInt().coerceAtLeast(96)
        val eccH = (srcH * eccScale).roundToInt().coerceAtLeast(96)

        val refGray = Mat()
        val refRgb32 = Mat()
        val accRgb = Mat.zeros(dstH, dstW, CvType.CV_32FC3)
        val accWeight = Mat.zeros(dstH, dstW, CvType.CV_32FC1)
        val criteria = TermCriteria(TermCriteria.COUNT + TermCriteria.EPS, 50, 1e-5)

        return try {
            run {
                val rgba = Mat()
                val rgb = Mat()
                val up = Mat()
                Utils.bitmapToMat(refBmp, rgba)
                Imgproc.cvtColor(rgba, rgb, Imgproc.COLOR_RGBA2RGB)

                val grayFull = Mat()
                Imgproc.cvtColor(rgb, grayFull, Imgproc.COLOR_RGB2GRAY)
                Imgproc.resize(grayFull, refGray, Size(eccW.toDouble(), eccH.toDouble()), 0.0, 0.0, Imgproc.INTER_AREA)
                Imgproc.GaussianBlur(refGray, refGray, Size(3.0, 3.0), 0.8)
                grayFull.release()

                if (dstW != srcW || dstH != srcH) {
                    Imgproc.resize(rgb, up, Size(dstW.toDouble(), dstH.toDouble()), 0.0, 0.0, Imgproc.INTER_LANCZOS4)
                } else {
                    rgb.copyTo(up)
                }
                up.convertTo(refRgb32, CvType.CV_32FC3)

                Core.addWeighted(accRgb, 1.0, refRgb32, 1.6, 0.0, accRgb)
                val ones = Mat.ones(dstH, dstW, CvType.CV_32FC1)
                Core.addWeighted(accWeight, 1.0, ones, 1.6, 0.0, accWeight)

                ones.release()
                up.release()
                rgb.release()
                rgba.release()
            }

            for (idx in 1 until frames.size) {
                val bmp = frames[idx]
                val rgba = Mat()
                val rgb = Mat()
                val grayFull = Mat()
                val grayEcc = Mat()
                val warp = Mat.eye(2, 3, CvType.CV_32FC1)
                val up = Mat()
                val shifted = Mat()
                val shifted32 = Mat()
                val diff = Mat()
                val diffGray = Mat()
                val diffBlur = Mat()
                val weightMask = Mat()

                try {
                    val normBmp = if (bmp.width == srcW && bmp.height == srcH) bmp
                    else Bitmap.createScaledBitmap(bmp, srcW, srcH, true)
                    Utils.bitmapToMat(normBmp, rgba)
                    if (normBmp !== bmp) normBmp.recycle()

                    Imgproc.cvtColor(rgba, rgb, Imgproc.COLOR_RGBA2RGB)
                    Imgproc.cvtColor(rgb, grayFull, Imgproc.COLOR_RGB2GRAY)
                    Imgproc.resize(grayFull, grayEcc, Size(eccW.toDouble(), eccH.toDouble()), 0.0, 0.0, Imgproc.INTER_AREA)
                    Imgproc.GaussianBlur(grayEcc, grayEcc, Size(3.0, 3.0), 0.8)

                    var useEuclidean = false
                    var eccOk = runCatching {
                        Video.findTransformECC(refGray, grayEcc, warp, Video.MOTION_EUCLIDEAN, criteria)
                        useEuclidean = true
                        true
                    }.getOrDefault(false)

                    if (!eccOk) {
                        warp.setTo(Scalar(0.0))
                        warp.put(0, 0, 1.0)
                        warp.put(1, 1, 1.0)
                        eccOk = runCatching {
                            Video.findTransformECC(refGray, grayEcc, warp, Video.MOTION_TRANSLATION, criteria)
                            true
                        }.getOrDefault(false)
                    }

                    // Todos os quadros usam Lanczos-4 para máxima fidelidade de detalhes
                    if (dstW != srcW || dstH != srcH) {
                        Imgproc.resize(rgb, up, Size(dstW.toDouble(), dstH.toDouble()), 0.0, 0.0, Imgproc.INTER_LANCZOS4)
                    } else {
                        rgb.copyTo(up)
                    }

                    if (eccOk) {
                        val a00 = warp.get(0, 0)?.getOrNull(0) ?: 1.0
                        val a01 = warp.get(0, 1)?.getOrNull(0) ?: 0.0
                        val a10 = warp.get(1, 0)?.getOrNull(0) ?: 0.0
                        val a11 = warp.get(1, 1)?.getOrNull(0) ?: 1.0
                        val dxEcc = warp.get(0, 2)?.getOrNull(0) ?: 0.0
                        val dyEcc = warp.get(1, 2)?.getOrNull(0) ?: 0.0

                        val factor = scale.toDouble() / eccScale.toDouble()
                        val dxDst = (dxEcc * factor).coerceIn(-dstW * 0.08, dstW * 0.08)
                        val dyDst = (dyEcc * factor).coerceIn(-dstH * 0.08, dstH * 0.08)

                        // Rejeita rotações absurdas (> 4 graus) para evitar deformações
                        val rotRad = kotlin.math.atan2(a10, a00)
                        val rotSafe = abs(rotRad) <= Math.toRadians(4.0)

                        if (abs(dxDst) > 0.05 || abs(dyDst) > 0.05 || (useEuclidean && rotSafe && abs(rotRad) > 0.0005)) {
                            val mShift = Mat.eye(2, 3, CvType.CV_32FC1)
                            if (useEuclidean && rotSafe) {
                                // Inverte a matriz euclidiana centrada na imagem
                                val c = cos(-rotRad)
                                val s = sin(-rotRad)
                                mShift.put(0, 0, c)
                                mShift.put(0, 1, -s)
                                mShift.put(1, 0, s)
                                mShift.put(1, 1, c)
                                mShift.put(0, 2, -dxDst)
                                mShift.put(1, 2, -dyDst)
                            } else {
                                mShift.put(0, 2, -dxDst)
                                mShift.put(1, 2, -dyDst)
                            }
                            Imgproc.warpAffine(
                                up,
                                shifted,
                                mShift,
                                Size(dstW.toDouble(), dstH.toDouble()),
                                Imgproc.INTER_LANCZOS4,
                                Core.BORDER_REPLICATE
                            )
                            mShift.release()
                        } else {
                            up.copyTo(shifted)
                        }
                    } else {
                        up.copyTo(shifted)
                    }

                    shifted.convertTo(shifted32, CvType.CV_32FC3)

                    // Anti-ghosting contínuo e suave: evita rejeitar ruído como se fosse movimento
                    Core.absdiff(shifted32, refRgb32, diff)
                    Imgproc.cvtColor(diff, diffGray, Imgproc.COLOR_RGB2GRAY)
                    Imgproc.GaussianBlur(diffGray, diffBlur, Size(5.0, 5.0), 1.2)
                    // Peso = clamp(1 - (diff - 8) / 28, 0.04, 1.0)
                    Core.subtract(diffBlur, Scalar(8.0), weightMask)
                    Core.multiply(weightMask, Scalar(-1.0 / 28.0), weightMask)
                    Core.add(weightMask, Scalar(1.0), weightMask)
                    Imgproc.threshold(weightMask, weightMask, 1.0, 1.0, Imgproc.THRESH_TRUNC)
                    Imgproc.threshold(weightMask, weightMask, 0.04, 0.0, Imgproc.THRESH_TOZERO)

                    // Eleva levemente o peso para o quadro ficar mais limpo em regiões estáveis
                    val eccConfidence = if (eccOk) 1.0 else 0.55
                    if (eccConfidence < 1.0) {
                        Core.multiply(weightMask, Scalar(eccConfidence), weightMask)
                    }

                    val weight3 = Mat()
                    Core.merge(listOf(weightMask, weightMask, weightMask), weight3)
                    val weightedFrame = Mat()
                    Core.multiply(shifted32, weight3, weightedFrame)

                    Core.add(accRgb, weightedFrame, accRgb)
                    Core.add(accWeight, weightMask, accWeight)

                    weight3.release()
                    weightedFrame.release()
                } finally {
                    runCatching { rgba.release() }
                    runCatching { rgb.release() }
                    runCatching { grayFull.release() }
                    runCatching { grayEcc.release() }
                    runCatching { warp.release() }
                    runCatching { up.release() }
                    runCatching { shifted.release() }
                    runCatching { shifted32.release() }
                    runCatching { diff.release() }
                    runCatching { diffGray.release() }
                    runCatching { diffBlur.release() }
                    runCatching { weightMask.release() }
                }
            }

            val weight3Final = Mat()
            Core.merge(listOf(accWeight, accWeight, accWeight), weight3Final)
            val fused32 = Mat()
            Core.divide(accRgb, weight3Final, fused32)
            weight3Final.release()

            val fused8 = Mat()
            fused32.convertTo(fused8, CvType.CV_8UC3)
            fused32.release()

            val rgbaOut = Mat()
            Imgproc.cvtColor(fused8, rgbaOut, Imgproc.COLOR_RGB2RGBA)
            fused8.release()

            val outBmp = Bitmap.createBitmap(dstW, dstH, Bitmap.Config.ARGB_8888)
            Utils.matToBitmap(rgbaOut, outBmp)
            rgbaOut.release()

            outBmp
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { refGray.release() }
            runCatching { refRgb32.release() }
            runCatching { accRgb.release() }
            runCatching { accWeight.release() }
        }
    }
}
