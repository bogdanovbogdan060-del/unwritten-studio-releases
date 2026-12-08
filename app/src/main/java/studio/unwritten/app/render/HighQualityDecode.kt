package studio.unwritten.app.render

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ColorSpace
import android.graphics.Matrix
import android.media.ExifInterface
import studio.unwritten.core.character.Pixels
import studio.unwritten.core.character.Resample
import java.io.File
import kotlin.math.max

/**
 * Decoding for character images: colours converted to sRGB (a Display P3 or Adobe RGB photo keeps its look
 * instead of being read as if it were sRGB), EXIF orientation applied, and the long side reduced to at most
 * maxDim by exact area averaging ([Resample]); never enlarged. The decoder's own power-of-two subsampling is
 * used only down to twice the target size, so it never decides the final quality.
 */
object HighQualityDecode {
    fun exifOrientation(f: File): Int = runCatching { ExifInterface(f.absolutePath).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL) }
        .getOrDefault(ExifInterface.ORIENTATION_NORMAL)

    fun read(file: File, maxDim: Int): Pixels? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, o)
        if (o.outWidth <= 0 || o.outHeight <= 0) return null
        var s = 1; while (max(o.outWidth, o.outHeight) / (s * 2) >= maxDim) s *= 2
        val opts = BitmapFactory.Options().apply {
            inSampleSize = s; inPreferredConfig = Bitmap.Config.ARGB_8888
            inPreferredColorSpace = ColorSpace.get(ColorSpace.Named.SRGB)
        }
        var b = BitmapFactory.decodeFile(file.absolutePath, opts) ?: return null
        val m = Matrix()
        when (exifOrientation(file)) {
            ExifInterface.ORIENTATION_ROTATE_90 -> m.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> m.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> m.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> m.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> m.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> { m.postRotate(90f); m.postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_TRANSVERSE -> { m.postRotate(270f); m.postScale(-1f, 1f) }
        }
        // rotations and flips by whole quarter turns move pixels exactly (no filtering)
        if (!m.isIdentity) b = Bitmap.createBitmap(b, 0, 0, b.width, b.height, m, false).also { if (it !== b) b.recycle() }
        val w = b.width; val h = b.height
        val px = try { IntArray(w * h).also { b.getPixels(it, 0, w, 0, 0, w, h) } } finally { b.recycle() }
        val decoded = Pixels(w, h, px)
        return Resample.downscale(decoded, maxDim)
    }
}
