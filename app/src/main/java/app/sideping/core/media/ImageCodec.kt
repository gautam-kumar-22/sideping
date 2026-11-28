package app.sideping.core.media

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import androidx.exifinterface.media.ExifInterface
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import javax.inject.Inject

/** Size limits for images SidePing sends or accepts. */
object MediaLimits {
    const val AVATAR_DIMENSION = 256
    const val AVATAR_MAX_ACCEPTED_DIMENSION = 512
    const val AVATAR_MAX_BYTES = 24 * 1024

    const val PHOTO_DIMENSION = 1280
    const val PHOTO_MAX_ACCEPTED_DIMENSION = 2048
    const val PHOTO_MAX_BYTES = 400 * 1024

    /** Largest file read from the photo picker before decoding. */
    const val SOURCE_MAX_BYTES = 30 * 1024 * 1024

    /** Refuse to decode anything bigger than this many pixels (decompression bombs). */
    const val MAX_SOURCE_PIXELS = 50_000_000L
}

/**
 * Turns untrusted image bytes into a fresh JPEG with no metadata (EXIF GPS etc. is dropped
 * because only pixels are re-encoded). Returns null if the input is not a decodable image
 * within the limits.
 */
interface ImageCodec {
    /**
     * @param maxSourceDimension reject inputs wider/taller than this (null = only the pixel cap)
     * @param applyOrientation rotate according to EXIF (for the user's own picks)
     */
    fun sanitize(
        input: ByteArray,
        targetDimension: Int,
        maxBytes: Int,
        square: Boolean,
        maxSourceDimension: Int?,
        applyOrientation: Boolean,
    ): ByteArray?

    fun avatarFromPick(input: ByteArray) =
        sanitize(input, MediaLimits.AVATAR_DIMENSION, MediaLimits.AVATAR_MAX_BYTES, square = true, maxSourceDimension = null, applyOrientation = true)

    fun avatarFromPeer(input: ByteArray) =
        sanitize(input, MediaLimits.AVATAR_DIMENSION, MediaLimits.AVATAR_MAX_BYTES, square = true, MediaLimits.AVATAR_MAX_ACCEPTED_DIMENSION, applyOrientation = false)

    fun photoFromPick(input: ByteArray) =
        sanitize(input, MediaLimits.PHOTO_DIMENSION, MediaLimits.PHOTO_MAX_BYTES, square = false, maxSourceDimension = null, applyOrientation = true)

    fun photoFromPeer(input: ByteArray) =
        sanitize(input, MediaLimits.PHOTO_DIMENSION, MediaLimits.PHOTO_MAX_BYTES, square = false, MediaLimits.PHOTO_MAX_ACCEPTED_DIMENSION, applyOrientation = false)
}

class AndroidImageCodec @Inject constructor() : ImageCodec {

    override fun sanitize(
        input: ByteArray,
        targetDimension: Int,
        maxBytes: Int,
        square: Boolean,
        maxSourceDimension: Int?,
        applyOrientation: Boolean,
    ): ByteArray? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(input, 0, input.size, bounds)
        val w = bounds.outWidth
        val h = bounds.outHeight
        if (w <= 0 || h <= 0) return null
        if (w.toLong() * h > MediaLimits.MAX_SOURCE_PIXELS) return null
        if (maxSourceDimension != null && (w > maxSourceDimension || h > maxSourceDimension)) return null

        var sample = 1
        while (maxOf(w, h) / (sample * 2) >= targetDimension) sample *= 2
        val decoded = BitmapFactory.decodeByteArray(input, 0, input.size, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: return null

        var bitmap = if (applyOrientation) rotate(decoded, orientation(input)) else decoded
        if (square) bitmap = centerCrop(bitmap)
        var dimension = targetDimension
        try {
            repeat(4) {
                val scaled = scaleToFit(bitmap, dimension)
                var quality = 85
                while (quality >= 40) {
                    val out = ByteArrayOutputStream()
                    scaled.compress(Bitmap.CompressFormat.JPEG, quality, out)
                    if (out.size() <= maxBytes) {
                        if (scaled !== bitmap) scaled.recycle()
                        return out.toByteArray()
                    }
                    quality -= 15
                }
                if (scaled !== bitmap) scaled.recycle()
                dimension = dimension * 3 / 4
            }
            return null
        } finally {
            bitmap.recycle()
        }
    }

    private fun orientation(input: ByteArray): Int =
        runCatching { ExifInterface(ByteArrayInputStream(input)).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL) }
            .getOrDefault(ExifInterface.ORIENTATION_NORMAL)

    private fun rotate(bitmap: Bitmap, orientation: Int): Bitmap {
        val degrees = when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            else -> return bitmap
        }
        val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, Matrix().apply { postRotate(degrees) }, true)
        if (rotated !== bitmap) bitmap.recycle()
        return rotated
    }

    private fun centerCrop(bitmap: Bitmap): Bitmap {
        val side = minOf(bitmap.width, bitmap.height)
        if (bitmap.width == side && bitmap.height == side) return bitmap
        val cropped = Bitmap.createBitmap(bitmap, (bitmap.width - side) / 2, (bitmap.height - side) / 2, side, side)
        if (cropped !== bitmap) bitmap.recycle()
        return cropped
    }

    private fun scaleToFit(bitmap: Bitmap, dimension: Int): Bitmap {
        val longest = maxOf(bitmap.width, bitmap.height)
        if (longest <= dimension) return bitmap
        val ratio = dimension.toFloat() / longest
        return Bitmap.createScaledBitmap(bitmap, (bitmap.width * ratio).toInt().coerceAtLeast(1), (bitmap.height * ratio).toInt().coerceAtLeast(1), true)
    }
}
