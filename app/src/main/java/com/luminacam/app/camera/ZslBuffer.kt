package com.luminacam.app.camera

import android.graphics.Bitmap
import androidx.camera.core.ImageProxy
import com.luminacam.app.processing.CaptureQualityDetector
import com.luminacam.app.processing.CaptureQualityReport
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Buffer circular para Zero Shutter Lag (ZSL).
 *
 * Mantém os últimos N frames da prévia da câmera (ImageAnalysis) em memória.
 * Thread-safe e protegido contra ImageProxy fechado / pressão de memória.
 */
class ZslBuffer private constructor(
    private val maxFrames: Int,
    private val maxDimension: Int
) {

    private val lock = Any()
    private val frames = ArrayDeque<ZslFrame>()
    private var frameCounter = 0L

    data class ZslFrame(
        val id: Long,
        val timestampMillis: Long,
        val bitmap: Bitmap,
        val quality: CaptureQualityReport
    )

    val size: Int
        get() = synchronized(lock) { frames.size }

    fun addFrame(imageProxy: ImageProxy) {
        val bitmap = imageProxyToBitmap(imageProxy) ?: return
        try {
            val now = System.currentTimeMillis()
            val quality = CaptureQualityDetector.analyze(bitmap)
            synchronized(lock) {
                val frame = ZslFrame(
                    id = frameCounter++,
                    timestampMillis = now,
                    bitmap = bitmap,
                    quality = quality
                )
                frames.addLast(frame)
                while (frames.size > maxFrames) {
                    val old = frames.removeFirst()
                    if (!old.bitmap.isRecycled) old.bitmap.recycle()
                }
            }
        } catch (_: Throwable) {
            if (!bitmap.isRecycled) bitmap.recycle()
        }
    }

    fun selectBestFrame(touchTimestampMillis: Long): ZslFrame? = synchronized(lock) {
        if (frames.isEmpty()) return null
        if (frames.size == 1) return frames.first()

        var bestFrame: ZslFrame? = null
        var bestScore = Float.NEGATIVE_INFINITY

        for (frame in frames) {
            val timeDiffMs = abs(frame.timestampMillis - touchTimestampMillis).toFloat()
            val timeScore = if (timeDiffMs <= 50f) 1.0f else (1.0f - (timeDiffMs - 50f) / 200f).coerceIn(0f, 1f)

            val qualityScore = frame.quality.sharpnessScore * 2.0f
            val exposureScore = if (frame.quality.highlightClipRatio > 0.3f || frame.quality.shadowClipRatio > 0.4f) {
                0.5f
            } else {
                1.0f
            }

            val motionPenalty = if (frame.quality.motionBlurRatio > 1.25f) 0.5f else 1.0f
            val finalScore = timeScore * 0.6f + qualityScore * 0.25f * exposureScore * motionPenalty * 0.15f

            if (finalScore > bestScore) {
                bestScore = finalScore
                bestFrame = frame
            }
        }

        bestFrame
    }

    fun popSelectedFrame(touchTimestampMillis: Long): ZslFrame? = synchronized(lock) {
        val selected = selectBestFrame(touchTimestampMillis)
        if (selected != null) {
            frames.remove(selected)
        }
        selected
    }

    fun extractSelectedBitmap(touchTimestampMillis: Long): Bitmap? = synchronized(lock) {
        val selected = selectBestFrame(touchTimestampMillis)
        if (selected != null) {
            frames.remove(selected)
        }
        selected?.bitmap
    }

    fun clear() = synchronized(lock) {
        for (frame in frames) {
            if (!frame.bitmap.isRecycled) frame.bitmap.recycle()
        }
        frames.clear()
    }

    private fun imageProxyToBitmap(imageProxy: ImageProxy): Bitmap? {
        return try {
            val mediaImage = imageProxy.image ?: return null
            val rotation = imageProxy.imageInfo.rotationDegrees

            val width = if (rotation == 90 || rotation == 270) imageProxy.height else imageProxy.width
            val height = if (rotation == 90 || rotation == 270) imageProxy.width else imageProxy.height

            val maxSide = maxOf(width, height)
            if (maxSide <= 0) return null

            val scale = if (maxSide > maxDimension) {
                maxDimension.toFloat() / maxSide.toFloat()
            } else 1f

            val targetWidth = (width * scale).roundToInt().coerceAtLeast(1)
            val targetHeight = (height * scale).roundToInt().coerceAtLeast(1)

            val yPlane = mediaImage.planes.getOrNull(0) ?: return null
            val yBuf = yPlane.buffer
            yBuf.rewind()
            val limit = yBuf.limit()
            val imgWidth = mediaImage.width
            val imgHeight = mediaImage.height
            if (imgWidth <= 0 || imgHeight <= 0) return null

            val bitmap = Bitmap.createBitmap(targetWidth, targetHeight, Bitmap.Config.ARGB_8888)
            val pixels = IntArray(targetWidth * targetHeight)

            val rowStride = yPlane.rowStride
            val pixelStride = yPlane.pixelStride.coerceAtLeast(1)

            for (y in 0 until targetHeight) {
                val srcY = (y * imgHeight / targetHeight).coerceIn(0, imgHeight - 1)
                val rowOffset = srcY * rowStride
                for (x in 0 until targetWidth) {
                    val srcX = (x * imgWidth / targetWidth).coerceIn(0, imgWidth - 1)
                    val idx = rowOffset + srcX * pixelStride
                    val byteVal = if (idx in 0 until limit) yBuf.get(idx).toInt() and 0xFF else 0
                    pixels[y * targetWidth + x] = (0xFF shl 24) or (byteVal shl 16) or (byteVal shl 8) or byteVal
                }
            }
            bitmap.setPixels(pixels, 0, targetWidth, 0, 0, targetWidth, targetHeight)
            bitmap
        } catch (_: Throwable) {
            null
        }
    }

    companion object {
        @Volatile private var instance: ZslBuffer? = null

        fun get(context: android.content.Context): ZslBuffer {
            return instance ?: synchronized(this) {
                instance ?: ZslBuffer(maxFrames = 3, maxDimension = 720).also { instance = it }
            }
        }

        fun reset() {
            synchronized(this) {
                instance?.clear()
                instance = null
            }
        }
    }
}
