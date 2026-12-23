package com.thejohnd0e.eaglet.media

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import androidx.exifinterface.media.ExifInterface
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InputStream

/** Types the device itself can show. Everything else is a cover and another app. */
private val photoExtensions =
    setOf("jpg", "jpeg", "jpe", "jfif", "png", "webp", "gif", "bmp", "heic", "heif", "avif", "ico")

fun isPhoto(ext: String): Boolean = ext.lowercase() in photoExtensions

object ImageDecoder {
    /** About 96 MB: one picture takes no more even before the final downscaling. */
    private const val MAX_PIXELS = 24_000_000L

    /**
     * The result's long side is at most [edgePx], the EXIF rotation is applied, nothing is enlarged.
     * `null` when the file is damaged, the format is unknown or there was not enough memory.
     */
    fun decode(file: File, edgePx: Int): Bitmap? = try {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, options)
        val (width, height) = options.outWidth to options.outHeight
        if (width <= 0 || height <= 0) {
            null
        } else {
            options.inJustDecodeBounds = false
            options.inSampleSize = sampleSize(width, height, edgePx)
            BitmapFactory.decodeFile(file.path, options)?.let { fit(it, edgePx, file) }
        }
    } catch (_: OutOfMemoryError) {
        null
    }

    internal fun sampleSize(width: Int, height: Int, edgePx: Int): Int {
        var sample = 1
        while (maxOf(width, height) / (sample * 2) >= edgePx) sample *= 2
        while ((width.toLong() / sample) * (height.toLong() / sample) > MAX_PIXELS) sample *= 2
        return sample
    }

    private fun fit(source: Bitmap, edgePx: Int, file: File): Bitmap {
        val matrix = Matrix()
        val scale = edgePx.toFloat() / maxOf(source.width, source.height)
        if (scale < 1) matrix.postScale(scale, scale)
        try {
            val exif = ExifInterface(file)
            if (exif.isFlipped) matrix.postScale(-1f, 1f)
            matrix.postRotate(exif.rotationDegrees.toFloat())
        } catch (_: IOException) {
            // Nothing is known about the rotation: show it as it is.
        }
        if (matrix.isIdentity) return source
        val result = Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
        if (result !== source) source.recycle()
        return result
    }
}

/** More than one frame in a GIF, WebP or APNG: the first one is shown, and the screen says so. */
internal fun isAnimated(stream: InputStream): Boolean {
    val input = DataInputStream(stream.buffered())
    return try {
        val head = ByteArray(6).also(input::readFully)
        when {
            head.startsWith("GIF8") -> gifHasSecondFrame(input)
            head.startsWith("RIFF") -> ByteArray(15).also(input::readFully).let {
                String(it, 2, 8, Charsets.ISO_8859_1) == "WEBPVP8X" && it[14].toInt() and 0x02 != 0
            }
            head.startsWith("\u0089PNG") -> pngHasAnimation(input)
            else -> false
        }
    } catch (_: EOFException) {
        false
    }
}

private fun ByteArray.startsWith(text: String) = text.indices.all { this[it] == text[it].code.toByte() }

private fun DataInputStream.skipFully(count: Long) {
    var left = count
    while (left > 0) {
        val skipped = skip(left)
        if (skipped > 0) left -= skipped else { readByte(); left-- }
    }
}

private fun gifHasSecondFrame(input: DataInputStream): Boolean {
    fun skipColors(flags: Int) {
        if (flags and 0x80 != 0) input.skipFully(3L shl ((flags and 0x07) + 1))
    }
    input.skipFully(4)
    val flags = input.readUnsignedByte()
    input.skipFully(2)
    skipColors(flags)
    var frames = 0
    while (true) {
        when (input.readUnsignedByte()) {
            0x21 -> input.skipFully(1)
            0x2C -> {
                if (++frames == 2) return true
                input.skipFully(8)
                skipColors(input.readUnsignedByte())
                input.skipFully(1)
            }
            else -> return false
        }
        while (true) {
            val size = input.readUnsignedByte()
            if (size == 0) break
            input.skipFully(size.toLong())
        }
    }
}

private fun pngHasAnimation(input: DataInputStream): Boolean {
    input.skipFully(2)
    while (true) {
        val length = input.readInt().toLong() and 0xFFFFFFFFL
        when (String(ByteArray(4).also(input::readFully), Charsets.ISO_8859_1)) {
            "acTL" -> return true
            "IDAT", "IEND" -> return false
        }
        input.skipFully(length + 4)
    }
}
