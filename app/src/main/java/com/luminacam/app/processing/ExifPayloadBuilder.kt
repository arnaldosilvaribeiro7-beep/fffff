package com.luminacam.app.processing

import androidx.exifinterface.media.ExifInterface
import com.luminacam.app.camera.SmartRawExifMeta
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Construtor puro em Kotlin de blocos EXIF JEITA CP-3451C ("Exif\0\0" + TIFF Little-Endian)
 * para injeção direta dentro de contêineres HEIF/HEIC via HeifWriter.addExifData().
 *
 * ZERO arquivo JPEG temporário é criado para gerar os metadados EXIF.
 */
object ExifPayloadBuilder {

    private const val TYPE_BYTE = 1
    private const val TYPE_ASCII = 2
    private const val TYPE_SHORT = 3
    private const val TYPE_LONG = 4
    private const val TYPE_RATIONAL = 5
    private const val TYPE_UNDEFINED = 7

    private data class IfdEntry(
        val tag: Int,
        val type: Int,
        val count: Int,
        val valueBytes: ByteArray
    )

    fun buildFromRawMeta(
        meta: SmartRawExifMeta,
        width: Int,
        height: Int
    ): ByteArray {
        val dateStr = meta.dateTimeOriginal ?: formatExifNow()
        val ifd0 = mutableListOf(
            asciiEntry(0x010F, meta.make.ifBlank { android.os.Build.MANUFACTURER }),
            asciiEntry(0x0110, meta.model.ifBlank { android.os.Build.MODEL }),
            shortEntry(0x0112, 1), // ORIENTATION_NORMAL (bitmap já está orientado)
            asciiEntry(0x0131, "LuminaCam SmartRAW"),
            asciiEntry(0x0132, dateStr),
            longEntry(0x0100, width),
            longEntry(0x0101, height)
        )

        val exifIfd = mutableListOf<IfdEntry>()
        meta.exposureTimeNs?.takeIf { it > 0L }?.let { ns ->
            exifIfd.add(rationalEntry(0x829A, ns.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), 1_000_000_000))
        }
        meta.aperture?.takeIf { it > 0f }?.let { fNum ->
            exifIfd.add(rationalEntry(0x829D, (fNum * 100f).roundToInt(), 100))
        }
        meta.iso?.takeIf { it > 0 }?.let { iso ->
            exifIfd.add(shortEntry(0x8827, iso.coerceAtMost(65535)))
        }
        exifIfd.add(asciiEntry(0x9003, dateStr)) // DateTimeOriginal
        exifIfd.add(asciiEntry(0x9004, dateStr)) // DateTimeDigitized
        meta.focalLengthMm?.takeIf { it > 0f }?.let { fl ->
            exifIfd.add(rationalEntry(0x920A, (fl * 1000f).roundToInt(), 1000))
        }
        exifIfd.add(shortEntry(0xA001, 1)) // ColorSpace = sRGB
        exifIfd.add(longEntry(0xA002, width)) // PixelXDimension
        exifIfd.add(longEntry(0xA003, height)) // PixelYDimension

        val gpsIfd = buildGpsEntries(
            latitude = meta.latitude,
            longitude = meta.longitude,
            altitude = meta.altitude
        )

        return assembleExifBlock(ifd0, exifIfd, gpsIfd)
    }

    fun buildFromExifInterface(
        source: ExifInterface?,
        width: Int,
        height: Int
    ): ByteArray {
        val nowStr = formatExifNow()
        val make = source?.getAttribute(ExifInterface.TAG_MAKE).takeUnless { it.isNullOrBlank() }
            ?: android.os.Build.MANUFACTURER
        val model = source?.getAttribute(ExifInterface.TAG_MODEL).takeUnless { it.isNullOrBlank() }
            ?: android.os.Build.MODEL
        val dateTime = source?.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)
            .takeUnless { it.isNullOrBlank() }
            ?: source?.getAttribute(ExifInterface.TAG_DATETIME).takeUnless { it.isNullOrBlank() }
            ?: nowStr

        val ifd0 = mutableListOf(
            asciiEntry(0x010F, make),
            asciiEntry(0x0110, model),
            shortEntry(0x0112, 1), // Bitmap já orientado
            asciiEntry(0x0131, "LuminaCam"),
            asciiEntry(0x0132, dateTime),
            longEntry(0x0100, width),
            longEntry(0x0101, height)
        )

        val exifIfd = mutableListOf<IfdEntry>()
        source?.getAttribute(ExifInterface.TAG_EXPOSURE_TIME)?.toDoubleOrNull()?.takeIf { it > 0.0 }?.let { sec ->
            if (sec >= 1.0) {
                exifIfd.add(rationalEntry(0x829A, (sec * 100.0).roundToInt(), 100))
            } else {
                val denom = (1.0 / sec).roundToInt().coerceIn(1, 100_000)
                exifIfd.add(rationalEntry(0x829A, 1, denom))
            }
        }
        source?.getAttribute(ExifInterface.TAG_F_NUMBER)?.toDoubleOrNull()?.takeIf { it > 0.0 }?.let { fNum ->
            exifIfd.add(rationalEntry(0x829D, (fNum * 100.0).roundToInt(), 100))
        }
        val iso = source?.getAttribute(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY)?.toIntOrNull()
            ?: source?.getAttribute(ExifInterface.TAG_ISO_SPEED_RATINGS)?.toIntOrNull()
        iso?.takeIf { it > 0 }?.let {
            exifIfd.add(shortEntry(0x8827, it.coerceAtMost(65535)))
        }
        exifIfd.add(asciiEntry(0x9003, dateTime))
        exifIfd.add(asciiEntry(0x9004, dateTime))
        source?.getAttribute(ExifInterface.TAG_SUBSEC_TIME_ORIGINAL)?.takeIf { it.isNotBlank() }?.let {
            exifIfd.add(asciiEntry(0x9291, it))
        }
        parseRationalDouble(source?.getAttribute(ExifInterface.TAG_FOCAL_LENGTH))?.takeIf { it > 0.0 }?.let { fl ->
            exifIfd.add(rationalEntry(0x920A, (fl * 1000.0).roundToInt(), 1000))
        }
        source?.getAttribute(ExifInterface.TAG_FLASH)?.toIntOrNull()?.let {
            exifIfd.add(shortEntry(0x9209, it and 0xFFFF))
        }
        source?.getAttribute(ExifInterface.TAG_WHITE_BALANCE)?.toIntOrNull()?.let {
            exifIfd.add(shortEntry(0xA403, it and 0xFFFF))
        }
        source?.getAttribute(ExifInterface.TAG_EXPOSURE_MODE)?.toIntOrNull()?.let {
            exifIfd.add(shortEntry(0xA402, it and 0xFFFF))
        }
        exifIfd.add(shortEntry(0xA001, 1)) // sRGB
        exifIfd.add(longEntry(0xA002, width))
        exifIfd.add(longEntry(0xA003, height))

        val latLong = source?.latLong
        val alt = source?.getAltitude(Double.NaN)?.takeIf { !it.isNaN() }
        val gpsIfd = if (latLong != null) {
            buildGpsEntries(latLong[0], latLong[1], alt)
        } else {
            emptyList()
        }

        return assembleExifBlock(ifd0, exifIfd, gpsIfd)
    }

    private fun buildGpsEntries(
        latitude: Double?,
        longitude: Double?,
        altitude: Double?
    ): List<IfdEntry> {
        if (latitude == null || longitude == null) return emptyList()
        val list = mutableListOf(
            asciiEntry(0x0001, if (latitude >= 0.0) "N" else "S"),
            gpsCoordEntry(0x0002, abs(latitude)),
            asciiEntry(0x0003, if (longitude >= 0.0) "E" else "W"),
            gpsCoordEntry(0x0004, abs(longitude))
        )
        if (altitude != null) {
            list.add(byteEntry(0x0005, if (altitude >= 0.0) 0 else 1))
            list.add(rationalEntry(0x0006, (abs(altitude) * 100.0).roundToInt(), 100))
        }
        return list
    }

    private fun assembleExifBlock(
        ifd0Base: List<IfdEntry>,
        exifIfd: List<IfdEntry>,
        gpsIfd: List<IfdEntry>
    ): ByteArray {
        val ifd0 = ifd0Base.toMutableList()
        val hasExif = exifIfd.isNotEmpty()
        val hasGps = gpsIfd.isNotEmpty()
        if (hasExif) ifd0.add(longEntry(0x8769, 0)) // Placeholder offset ExifIFD
        if (hasGps) ifd0.add(longEntry(0x8825, 0)) // Placeholder offset GPS IFD

        val sortedIfd0 = ifd0.sortedBy { it.tag }
        val sortedExif = exifIfd.sortedBy { it.tag }
        val sortedGps = gpsIfd.sortedBy { it.tag }

        // TIFF starts at byte 0 inside tiffBytes
        val ifd0Offset = 8
        val ifd0Size = 2 + sortedIfd0.size * 12 + 4
        val ifd0ExtraOffset = ifd0Offset + ifd0Size
        val ifd0ExtraSize = extraBytesSize(sortedIfd0)

        val exifOffset = ifd0ExtraOffset + ifd0ExtraSize
        val exifSize = if (hasExif) 2 + sortedExif.size * 12 + 4 else 0
        val exifExtraOffset = exifOffset + exifSize
        val exifExtraSize = if (hasExif) extraBytesSize(sortedExif) else 0

        val gpsOffset = exifExtraOffset + exifExtraSize
        val gpsSize = if (hasGps) 2 + sortedGps.size * 12 + 4 else 0
        val gpsExtraOffset = gpsOffset + gpsSize
        val gpsExtraSize = if (hasGps) extraBytesSize(sortedGps) else 0

        val totalTiffSize = gpsExtraOffset + gpsExtraSize

        // Patch pointer offsets into IFD0
        val patchedIfd0 = sortedIfd0.map { entry ->
            when (entry.tag) {
                0x8769 -> longEntry(0x8769, exifOffset)
                0x8825 -> longEntry(0x8825, gpsOffset)
                else -> entry
            }
        }

        val buf = ByteBuffer.allocate(6 + totalTiffSize).order(ByteOrder.LITTLE_ENDIAN)
        // JEITA Exif identifier
        buf.put("Exif\u0000\u0000".toByteArray(StandardCharsets.US_ASCII))
        val tiffStart = buf.position()

        // TIFF Header: "II", 42, offset to IFD0 (8)
        buf.put('I'.code.toByte())
        buf.put('I'.code.toByte())
        buf.putShort(42.toShort())
        buf.putInt(ifd0Offset)

        writeIfd(buf, tiffStart, patchedIfd0, ifd0ExtraOffset)
        if (hasExif) writeIfd(buf, tiffStart, sortedExif, exifExtraOffset)
        if (hasGps) writeIfd(buf, tiffStart, sortedGps, gpsExtraOffset)

        return buf.array()
    }

    private fun writeIfd(
        buf: ByteBuffer,
        tiffStart: Int,
        entries: List<IfdEntry>,
        extraStartOffset: Int
    ) {
        buf.putShort(entries.size.toShort())
        val extraStream = ByteArrayOutputStream()
        var currentExtraOffset = extraStartOffset

        for (entry in entries) {
            buf.putShort(entry.tag.toShort())
            buf.putShort(entry.type.toShort())
            buf.putInt(entry.count)
            if (entry.valueBytes.size <= 4) {
                buf.put(entry.valueBytes)
                for (i in entry.valueBytes.size until 4) {
                    buf.put(0.toByte())
                }
            } else {
                buf.putInt(currentExtraOffset)
                extraStream.write(entry.valueBytes)
                currentExtraOffset += entry.valueBytes.size
                if ((entry.valueBytes.size and 1) == 1) {
                    extraStream.write(0)
                    currentExtraOffset += 1
                }
            }
        }
        buf.putInt(0) // next IFD = 0
        val extra = extraStream.toByteArray()
        if (extra.isNotEmpty()) {
            buf.put(extra)
        }
        // Keep sanity: buffer position matches expected end
        check(buf.position() >= tiffStart)
    }

    private fun extraBytesSize(entries: List<IfdEntry>): Int {
        var total = 0
        for (e in entries) {
            if (e.valueBytes.size > 4) {
                total += e.valueBytes.size
                if ((e.valueBytes.size and 1) == 1) total += 1
            }
        }
        return total
    }

    private fun asciiEntry(tag: Int, value: String): IfdEntry {
        val bytes = (value + "\u0000").toByteArray(StandardCharsets.US_ASCII)
        return IfdEntry(tag, TYPE_ASCII, bytes.size, bytes)
    }

    private fun byteEntry(tag: Int, value: Int): IfdEntry {
        return IfdEntry(tag, TYPE_BYTE, 1, byteArrayOf((value and 0xFF).toByte()))
    }

    private fun shortEntry(tag: Int, value: Int): IfdEntry {
        val b = ByteBuffer.allocate(2).order(ByteOrder.LITTLE_ENDIAN).putShort(value.toShort()).array()
        return IfdEntry(tag, TYPE_SHORT, 1, b)
    }

    private fun longEntry(tag: Int, value: Int): IfdEntry {
        val b = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(value).array()
        return IfdEntry(tag, TYPE_LONG, 1, b)
    }

    private fun rationalEntry(tag: Int, num: Int, den: Int): IfdEntry {
        val b = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(num.coerceAtLeast(0))
            .putInt(den.coerceAtLeast(1))
            .array()
        return IfdEntry(tag, TYPE_RATIONAL, 1, b)
    }

    private fun gpsCoordEntry(tag: Int, decimalAbs: Double): IfdEntry {
        val deg = decimalAbs.toInt()
        val minFull = (decimalAbs - deg) * 60.0
        val min = minFull.toInt()
        val secScaled = ((minFull - min) * 60.0 * 10000.0).roundToInt().coerceAtLeast(0)
        val b = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(deg).putInt(1)
            .putInt(min).putInt(1)
            .putInt(secScaled).putInt(10000)
            .array()
        return IfdEntry(tag, TYPE_RATIONAL, 3, b)
    }

    private fun parseRationalDouble(raw: String?): Double? {
        if (raw.isNullOrBlank()) return null
        return if (raw.contains('/')) {
            val parts = raw.split('/')
            val n = parts.getOrNull(0)?.toDoubleOrNull() ?: return null
            val d = parts.getOrNull(1)?.toDoubleOrNull()?.takeIf { it != 0.0 } ?: return null
            n / d
        } else {
            raw.toDoubleOrNull()
        }
    }

    private fun formatExifNow(): String {
        return SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).format(Date())
    }
}
