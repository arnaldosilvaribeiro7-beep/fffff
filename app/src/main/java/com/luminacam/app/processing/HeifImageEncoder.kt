package com.luminacam.app.processing

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.heifwriter.HeifWriter
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import kotlin.math.max
import kotlin.math.roundToInt

data class HeifEncoderDetail(
    val name: String,
    val mimeType: String,
    val isHardware: Boolean,
    val maxWidth: Int,
    val maxHeight: Int,
    val qualityUpper: Int,
    val supportsMain10: Boolean
)

data class HeifSupportInfo(
    val isSupported: Boolean,
    val hasHardwareHeic: Boolean,
    val hasHardwareHevc: Boolean,
    val hasSoftwareFallback: Boolean,
    val supportsMain10Profile: Boolean,
    val preferredEncoderName: String?,
    val maxQuality: Int,
    val summaryLabel: String,
    val encoders: List<HeifEncoderDetail>
)

sealed class HeifSaveResult {
    data class Success(
        val uri: Uri,
        val encoderPath: String,
        val qualityUsed: Int,
        val width: Int,
        val height: Int
    ) : HeifSaveResult()

    data class Failure(val reason: String) : HeifSaveResult()
}

/**
 * Codificador real HEIF/HEIC (image/heic, extensão .heic) para Android 10–14+:
 *
 * - Detecta em tempo de execução encoders reais via MediaCodecList (hardware HEIC,
 *   software HEIC, hardware HEVC, software HEVC).
 * - Detecta suporte real a HEVC Main10 sem jamais simular 10-bit a partir de 8-bit.
 * - Codifica diretamente dos pixels processados para HEIF/HEIC — ZERO JPEG intermediário.
 * - Injeta metadados EXIF genuínos dentro do contêiner ISOBMFF (via HeifWriter.addExifData).
 * - Valida a assinatura ftyp real (heic/heix/mif1/hevc) antes de publicar na galeria.
 * - NUNCA salva silenciosamente um JPEG renomeado para .heic.
 */
object HeifImageEncoder {

    private const val MIME_HEIC = "image/vnd.android.heic"
    private const val MIME_HEVC = MediaFormat.MIMETYPE_VIDEO_HEVC

    fun inspectHeifSupport(): HeifSupportInfo {
        val list = runCatching { MediaCodecList(MediaCodecList.ALL_CODECS).codecInfos }
            .getOrDefault(emptyArray())
        val found = mutableListOf<HeifEncoderDetail>()

        for (info in list) {
            if (!info.isEncoder) continue
            for (type in info.supportedTypes) {
                if (!type.equals(MIME_HEIC, true) && !type.equals(MIME_HEVC, true)) continue
                val isHardware = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    !info.isSoftwareOnly
                } else {
                    !info.name.contains("OMX.google", true) && !info.name.contains("c2.android", true)
                }
                val caps = runCatching { info.getCapabilitiesForType(type) }.getOrNull() ?: continue
                val videoCaps = caps.videoCapabilities
                val maxW = videoCaps?.supportedWidths?.upper ?: 4096
                val maxH = videoCaps?.supportedHeights?.upper ?: 4096
                val qUpper = runCatching {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                        caps.encoderCapabilities?.qualityRange?.upper ?: 100
                    } else 100
                }.getOrDefault(100)
                val supportsMain10 = caps.profileLevels.any {
                    it.profile == MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10 ||
                        it.profile == MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10HDR10
                }
                found.add(
                    HeifEncoderDetail(
                        name = info.name,
                        mimeType = type,
                        isHardware = isHardware,
                        maxWidth = maxW,
                        maxHeight = maxH,
                        qualityUpper = qUpper.coerceIn(50, 100),
                        supportsMain10 = supportsMain10
                    )
                )
            }
        }

        val hwHeic = found.firstOrNull { it.mimeType.equals(MIME_HEIC, true) && it.isHardware }
        val swHeic = found.firstOrNull { it.mimeType.equals(MIME_HEIC, true) && !it.isHardware }
        val hwHevc = found.firstOrNull { it.mimeType.equals(MIME_HEVC, true) && it.isHardware }
        val swHevc = found.firstOrNull { it.mimeType.equals(MIME_HEVC, true) && !it.isHardware }
        val preferred = hwHeic ?: hwHevc ?: swHeic ?: swHevc
        val canMuxHeif = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && preferred != null

        val summary = when {
            hwHeic != null -> "HEIC hardware (${hwHeic.name}) • Q${hwHeic.qualityUpper}"
            hwHevc != null -> "HEVC hardware → HEIF (${hwHevc.name})"
            swHeic != null -> "HEIC software (${swHeic.name})"
            swHevc != null -> "HEVC software → HEIF (${swHevc.name})"
            else -> "Nenhum encoder HEIF/HEVC encontrado neste dispositivo"
        }

        return HeifSupportInfo(
            isSupported = canMuxHeif,
            hasHardwareHeic = hwHeic != null,
            hasHardwareHevc = hwHevc != null,
            hasSoftwareFallback = swHeic != null || swHevc != null,
            supportsMain10Profile = found.any { it.supportsMain10 },
            preferredEncoderName = preferred?.name,
            maxQuality = preferred?.qualityUpper ?: 100,
            summaryLabel = summary,
            encoders = found
        )
    }

    /**
     * Codifica o Bitmap final em um arquivo .heic genuíno e publica no MediaStore (image/heic).
     * Nunca grava JPEG fingindo ser HEIF.
     */
    fun saveHeifToGallery(
        context: Context,
        bitmap: Bitmap,
        prefix: String,
        exifBytes: ByteArray? = null
    ): HeifSaveResult {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            return HeifSaveResult.Failure("Codificação HEIF requer Android 9 (API 28) ou superior.")
        }

        val support = inspectHeifSupport()
        if (!support.isSupported) {
            return HeifSaveResult.Failure(support.summaryLabel)
        }

        // Encoders HEVC/HEIF exigem dimensões pares; se ímpar, apara no máximo 1 px (sem redimensionar!)
        val encodeW = bitmap.width and 1.inv()
        val encodeH = bitmap.height and 1.inv()
        if (encodeW < 64 || encodeH < 64) {
            return HeifSaveResult.Failure("Dimensões inválidas para HEIF: ${bitmap.width}×${bitmap.height}")
        }

        val sourceForEncode = if (encodeW == bitmap.width && encodeH == bitmap.height) {
            bitmap
        } else {
            Bitmap.createBitmap(bitmap, 0, 0, encodeW, encodeH)
        }

        val cacheDir = File(context.cacheDir, "heif_out").apply { mkdirs() }
        val tempHeic = File(cacheDir, "tmp_${System.currentTimeMillis()}.heic")
        val qualityTarget = support.maxQuality.coerceIn(90, 100)

        try {
            var encodedPathLabel: String? = null
            var lastError: String? = null

            // Tentativa 1: HeifWriter oficial em modo grade (melhor compatibilidade em 12MP/50MP + EXIF nativo)
            try {
                encodeWithHeifWriter(
                    bitmap = sourceForEncode,
                    outFile = tempHeic,
                    quality = qualityTarget,
                    gridEnabled = true,
                    exifBytes = exifBytes
                )
                if (isValidHeifFile(tempHeic)) {
                    encodedPathLabel = "HeifWriter (grid, Q$qualityTarget)"
                }
            } catch (t: Throwable) {
                lastError = "HeifWriter(grid): ${t.message}"
                runCatching { tempHeic.delete() }
            }

            // Tentativa 2: HeifWriter sem grade (caso algum firmware rejeite tile mode)
            if (encodedPathLabel == null) {
                try {
                    val fallbackQ = qualityTarget.coerceAtMost(96)
                    encodeWithHeifWriter(
                        bitmap = sourceForEncode,
                        outFile = tempHeic,
                        quality = fallbackQ,
                        gridEnabled = false,
                        exifBytes = exifBytes
                    )
                    if (isValidHeifFile(tempHeic)) {
                        encodedPathLabel = "HeifWriter (full-frame, Q$fallbackQ)"
                    }
                } catch (t: Throwable) {
                    lastError = "HeifWriter(no-grid): ${t.message}"
                    runCatching { tempHeic.delete() }
                }
            }

            // Tentativa 3: Encoder HEVC direto (MediaCodec video/hevc → MediaMuxer MUXER_OUTPUT_HEIF)
            if (encodedPathLabel == null) {
                try {
                    encodeWithDirectMediaCodecHeif(
                        bitmap = sourceForEncode,
                        outFile = tempHeic,
                        preferredEncoder = support.encoders.firstOrNull {
                            it.mimeType.equals(MIME_HEVC, true) && it.isHardware
                        } ?: support.encoders.firstOrNull { it.mimeType.equals(MIME_HEVC, true) }
                    )
                    if (isValidHeifFile(tempHeic)) {
                        encodedPathLabel = "MediaCodec HEVC → MediaMuxer HEIF"
                    }
                } catch (t: Throwable) {
                    lastError = "MediaCodec(HEVC): ${t.message}"
                    runCatching { tempHeic.delete() }
                }
            }

            if (encodedPathLabel == null || !isValidHeifFile(tempHeic)) {
                return HeifSaveResult.Failure(
                    "Falha ao codificar HEIF/HEIC (${lastError ?: "contêiner inválido"})."
                )
            }

            val filename = "${prefix}_${System.currentTimeMillis()}.heic"
            val uri = publishToMediaStore(context, tempHeic, filename)
                ?: return HeifSaveResult.Failure("Não foi possível gravar o arquivo HEIC na Galeria.")

            return HeifSaveResult.Success(
                uri = uri,
                encoderPath = encodedPathLabel,
                qualityUsed = qualityTarget,
                width = encodeW,
                height = encodeH
            )
        } finally {
            if (sourceForEncode !== bitmap && !sourceForEncode.isRecycled) {
                sourceForEncode.recycle()
            }
            runCatching { tempHeic.delete() }
        }
    }

    private fun encodeWithHeifWriter(
        bitmap: Bitmap,
        outFile: File,
        quality: Int,
        gridEnabled: Boolean,
        exifBytes: ByteArray?
    ) {
        if (outFile.exists()) outFile.delete()
        val writer = HeifWriter.Builder(
            outFile.absolutePath,
            bitmap.width,
            bitmap.height,
            HeifWriter.INPUT_MODE_BITMAP
        )
            .setQuality(quality.coerceIn(1, 100))
            .setMaxImages(1)
            .setGridEnabled(gridEnabled)
            .setRotation(0)
            .build()

        var started = false
        try {
            writer.start()
            started = true
            writer.addBitmap(bitmap)
            if (exifBytes != null && exifBytes.size > 8) {
                runCatching {
                    writer.addExifData(0, exifBytes, 0, exifBytes.size)
                }
            }
            writer.stop(15_000L)
            started = false
        } finally {
            runCatching {
                if (started) writer.stop(2_000L)
            }
            runCatching { writer.close() }
        }
    }

    /**
     * Fallback nativo de baixo nível (zero JPEG): converte pixels RGBA diretamente
     * para YUV420 BT.709 full-range e codifica via MediaCodec HEVC em contêiner HEIF.
     */
    private fun encodeWithDirectMediaCodecHeif(
        bitmap: Bitmap,
        outFile: File,
        preferredEncoder: HeifEncoderDetail?
    ) {
        if (outFile.exists()) outFile.delete()
        val width = bitmap.width
        val height = bitmap.height
        val encoderName = preferredEncoder?.name
        val codec = if (encoderName != null) {
            MediaCodec.createByCodecName(encoderName)
        } else {
            MediaCodec.createEncoderByType(MIME_HEVC)
        }
        val muxer = MediaMuxer(outFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_HEIF)
        var muxerStarted = false

        try {
            val caps = codec.codecInfo.getCapabilitiesForType(MIME_HEVC)
            val colorFormat = pickBestYuv420Format(caps.colorFormats)
                ?: throw IllegalStateException("Nenhum formato YUV420 compatível no encoder HEVC")

            val format = MediaFormat.createVideoFormat(MIME_HEVC, width, height).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, colorFormat)
                // Usa qualidade máxima constante se suportada, senão alto bitrate adaptativo
                val supportsCq = caps.encoderCapabilities?.isBitrateModeSupported(
                    MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CQ
                ) == true
                if (supportsCq) {
                    setInteger(
                        MediaFormat.KEY_BITRATE_MODE,
                        MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CQ
                    )
                    val maxQ = caps.encoderCapabilities?.qualityRange?.upper ?: 95
                    setInteger(MediaFormat.KEY_QUALITY, maxQ.coerceIn(85, 100))
                } else {
                    val pixels = width.toLong() * height.toLong()
                    val targetBitrate = (pixels * 3.5).roundToInt().coerceIn(8_000_000, 60_000_000)
                    setInteger(MediaFormat.KEY_BIT_RATE, targetBitrate)
                }
                setInteger(MediaFormat.KEY_FRAME_RATE, 1)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 0)
                setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT709)
                setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_FULL)
                setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
            }

            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()

            val yuvData = rgbaBitmapToYuv420(bitmap, colorFormat)
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var trackIndex = -1
            var spins = 0

            while (!outputDone && spins < 400) {
                spins++
                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(10_000L)
                    if (inIdx >= 0) {
                        val inBuf: ByteBuffer? = codec.getInputBuffer(inIdx)
                        if (inBuf != null) {
                            inBuf.clear()
                            val toCopy = minOf(yuvData.size, inBuf.remaining())
                            inBuf.put(yuvData, 0, toCopy)
                            codec.queueInputBuffer(
                                inIdx,
                                0,
                                toCopy,
                                0L,
                                MediaCodec.BUFFER_FLAG_END_OF_STREAM
                            )
                            inputDone = true
                        }
                    }
                }

                val outIdx = codec.dequeueOutputBuffer(info, 15_000L)
                when {
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        if (!muxerStarted) {
                            trackIndex = muxer.addTrack(codec.outputFormat)
                            muxer.start()
                            muxerStarted = true
                        }
                    }
                    outIdx >= 0 -> {
                        val outBuf = codec.getOutputBuffer(outIdx)
                        val isConfig = (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                        if (outBuf != null && !isConfig && info.size > 0 && muxerStarted) {
                            outBuf.position(info.offset)
                            outBuf.limit(info.offset + info.size)
                            muxer.writeSampleData(trackIndex, outBuf, info)
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                        if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            outputDone = true
                        }
                    }
                }
            }
        } finally {
            runCatching { codec.stop() }
            runCatching { codec.release() }
            runCatching { if (muxerStarted) muxer.stop() }
            runCatching { muxer.release() }
        }
    }

    private fun pickBestYuv420Format(formats: IntArray): Int? {
        val preferred = intArrayOf(
            MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar,
            MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar,
            MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible
        )
        return preferred.firstOrNull { formats.contains(it) }
    }

    /**
     * Conversão direta RGB → YUV420 BT.709 full-range [0..255] com média de área 2×2
     * nos planos cromáticos (reduz aliasing cromático em linhas diagonais).
     */
    private fun rgbaBitmapToYuv420(bitmap: Bitmap, colorFormat: Int): ByteArray {
        val w = bitmap.width
        val h = bitmap.height
        val ySize = w * h
        val uvSize = ySize / 4
        val out = ByteArray(ySize + uvSize * 2)
        val semiPlanar = colorFormat == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar

        val pixels = IntArray(ySize)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)

        var uvIndex = 0
        for (y in 0 until h) {
            val rowOff = y * w
            for (x in 0 until w) {
                val c = pixels[rowOff + x]
                val r = (c shr 16) and 0xFF
                val g = (c shr 8) and 0xFF
                val b = c and 0xFF
                // BT.709 full-range Y
                val yv = (0.2126f * r + 0.7152f * g + 0.0722f * b).roundToInt().coerceIn(0, 255)
                out[rowOff + x] = yv.toByte()
            }
        }

        for (y in 0 until h step 2) {
            val row0 = y * w
            val row1 = (y + 1).coerceAtMost(h - 1) * w
            for (x in 0 until w step 2) {
                val x1 = (x + 1).coerceAtMost(w - 1)
                val p00 = pixels[row0 + x]
                val p01 = pixels[row0 + x1]
                val p10 = pixels[row1 + x]
                val p11 = pixels[row1 + x1]
                val r = (((p00 shr 16) and 0xFF) + ((p01 shr 16) and 0xFF) +
                    ((p10 shr 16) and 0xFF) + ((p11 shr 16) and 0xFF)) * 0.25f
                val g = (((p00 shr 8) and 0xFF) + ((p01 shr 8) and 0xFF) +
                    ((p10 shr 8) and 0xFF) + ((p11 shr 8) and 0xFF)) * 0.25f
                val b = ((p00 and 0xFF) + (p01 and 0xFF) + (p10 and 0xFF) + (p11 and 0xFF)) * 0.25f

                // BT.709 full-range Cb (U) / Cr (V)
                val u = (128f - 0.1146f * r - 0.3854f * g + 0.5000f * b).roundToInt().coerceIn(0, 255)
                val v = (128f + 0.5000f * r - 0.4542f * g - 0.0458f * b).roundToInt().coerceIn(0, 255)

                if (semiPlanar) {
                    out[ySize + uvIndex * 2] = u.toByte()
                    out[ySize + uvIndex * 2 + 1] = v.toByte()
                } else {
                    out[ySize + uvIndex] = u.toByte()
                    out[ySize + uvSize + uvIndex] = v.toByte()
                }
                uvIndex++
            }
        }
        return out
    }

    /**
     * Verifica se o arquivo começa com um box ISOBMFF 'ftyp' real de imagem HEIF/HEIC.
     */
    fun isValidHeifFile(file: File): Boolean {
        if (!file.exists() || file.length() < 24L) return false
        return runCatching {
            val header = ByteArray(32)
            val read = FileInputStream(file).use { it.read(header) }
            if (read < 16) return false
            val boxType = String(header, 4, 4, Charsets.US_ASCII)
            if (boxType != "ftyp") return false
            val brands = String(header, 8, (read - 8).coerceAtMost(24), Charsets.US_ASCII)
            brands.contains("heic") ||
                brands.contains("heix") ||
                brands.contains("hevc") ||
                brands.contains("hevx") ||
                brands.contains("mif1") ||
                brands.contains("msf1")
        }.getOrDefault(false)
    }

    private fun publishToMediaStore(
        context: Context,
        sourceHeic: File,
        filename: String
    ): Uri? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, filename)
                put(MediaStore.Images.Media.MIME_TYPE, "image/heic")
                put(
                    MediaStore.Images.Media.RELATIVE_PATH,
                    "${Environment.DIRECTORY_PICTURES}/LuminaCam"
                )
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: return null
            try {
                resolver.openOutputStream(uri)?.use { out ->
                    FileInputStream(sourceHeic).use { input ->
                        input.copyTo(out, bufferSize = 64 * 1024)
                    }
                } ?: throw IllegalStateException("OutputStream nulo")
                values.clear()
                values.put(MediaStore.Images.Media.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
                uri
            } catch (_: Throwable) {
                runCatching { resolver.delete(uri, null, null) }
                null
            }
        } else {
            @Suppress("DEPRECATION")
            val dir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES),
                "LuminaCam"
            )
            if (!dir.exists()) dir.mkdirs()
            val dest = File(dir, filename)
            FileInputStream(sourceHeic).use { input ->
                FileOutputStream(dest).use { out ->
                    input.copyTo(out, bufferSize = 64 * 1024)
                }
            }
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DATA, dest.absolutePath)
                put(MediaStore.Images.Media.MIME_TYPE, "image/heic")
            }
            context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: Uri.fromFile(dest)
        }
    }
}
