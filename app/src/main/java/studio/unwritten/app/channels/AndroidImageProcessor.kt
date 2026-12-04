package studio.unwritten.app.channels

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import studio.unwritten.core.channels.ChannelException
import studio.unwritten.core.channels.ImageInfo
import studio.unwritten.core.channels.ImageProcessor
import java.io.File
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Bitmap-based image work for channel logos and character references. Everything stays on the device.
 * The original upload is never modified; the working copy is a PNG with EXIF orientation applied,
 * scaled down (never up) to the size limit, keeping transparency.
 */
class AndroidImageProcessor : ImageProcessor {
    override fun inspect(file: File): ImageInfo? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, o)
        if (o.outWidth <= 0 || o.outHeight <= 0) return null
        // Transparency needs pixels; a small sampled decode is enough to tell.
        val sample = BitmapFactory.Options().apply { inSampleSize = sampleFor(o.outWidth, o.outHeight, 256) }
        val small = BitmapFactory.decodeFile(file.absolutePath, sample) ?: return null
        val alpha = try { hasTransparency(small) } finally { small.recycle() }
        val (w, h) = orientedSize(file, o.outWidth, o.outHeight)
        return ImageInfo(w, h, alpha)
    }

    override fun makeWorkingCopy(original: File, out: File, maxDim: Int): ImageInfo {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(original.absolutePath, bounds)
        if (bounds.outWidth <= 0) throw ChannelException("The file is not an image that can be opened")
        val opts = BitmapFactory.Options().apply { inSampleSize = sampleFor(bounds.outWidth, bounds.outHeight, maxDim); inPreferredConfig = Bitmap.Config.ARGB_8888 }
        val decoded = BitmapFactory.decodeFile(original.absolutePath, opts) ?: throw ChannelException("The file is not an image that can be opened")
        val m = Matrix()
        when (exifOrientation(original)) {
            ExifInterface.ORIENTATION_ROTATE_90 -> m.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> m.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> m.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> m.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> m.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> { m.postRotate(90f); m.postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_TRANSVERSE -> { m.postRotate(270f); m.postScale(-1f, 1f) }
        }
        val longSide = max(decoded.width, decoded.height)
        if (longSide > maxDim) { val s = maxDim.toFloat() / longSide; m.postScale(s, s) }
        val result = if (m.isIdentity) decoded else Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, m, true).also { if (it !== decoded) decoded.recycle() }
        try {
            out.parentFile?.mkdirs()
            out.outputStream().use { if (!result.compress(Bitmap.CompressFormat.PNG, 100, it)) throw ChannelException("Could not save the image") }
            return ImageInfo(result.width, result.height, hasTransparency(result))
        } finally { result.recycle() }
    }

    private fun exifOrientation(f: File): Int = runCatching { ExifInterface(f.absolutePath).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL) }
        .getOrDefault(ExifInterface.ORIENTATION_NORMAL)

    private fun orientedSize(f: File, w: Int, h: Int): Pair<Int, Int> = when (exifOrientation(f)) {
        ExifInterface.ORIENTATION_ROTATE_90, ExifInterface.ORIENTATION_ROTATE_270, ExifInterface.ORIENTATION_TRANSPOSE, ExifInterface.ORIENTATION_TRANSVERSE -> h to w
        else -> w to h
    }

    private fun sampleFor(w: Int, h: Int, target: Int): Int { var s = 1; while (max(w, h) / (s * 2) >= target) s *= 2; return s }

    /** True only if some pixel is actually see-through (a PNG with an unused alpha channel counts as opaque). */
    private fun hasTransparency(b: Bitmap): Boolean {
        if (!b.hasAlpha()) return false
        val step = max(1, (max(b.width, b.height) / 256f).roundToInt())
        val row = IntArray(b.width)
        var y = 0
        while (y < b.height) {
            b.getPixels(row, 0, b.width, 0, y, b.width, 1)
            var x = 0
            while (x < b.width) { if ((row[x] ushr 24) < 250) return true; x += step }
            y += step
        }
        return false
    }
}

/** Bitmap decode/encode for character drafts (orientation-corrected through the working copies). */
class AndroidPixelIO : studio.unwritten.core.character.PixelIO {
    override fun read(file: File, maxDim: Int): studio.unwritten.core.character.Pixels? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, o)
        if (o.outWidth <= 0) return null
        var s = 1; while (max(o.outWidth, o.outHeight) / (s * 2) >= maxDim) s *= 2
        val b = BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply { inSampleSize = s; inPreferredConfig = Bitmap.Config.ARGB_8888 }) ?: return null
        try {
            val px = IntArray(b.width * b.height); b.getPixels(px, 0, b.width, 0, 0, b.width, b.height)
            return studio.unwritten.core.character.Pixels(b.width, b.height, px)
        } finally { b.recycle() }
    }

    override fun writePng(p: studio.unwritten.core.character.Pixels, file: File) {
        val b = Bitmap.createBitmap(p.argb, p.width, p.height, Bitmap.Config.ARGB_8888)
        try {
            file.parentFile?.mkdirs()
            file.outputStream().use { if (!b.compress(Bitmap.CompressFormat.PNG, 100, it)) throw ChannelException("Could not save the image") }
        } finally { b.recycle() }
    }
}
