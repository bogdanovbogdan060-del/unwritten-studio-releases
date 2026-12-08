package studio.unwritten.app.render

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.PorterDuff
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Typeface
import androidx.core.content.res.ResourcesCompat
import studio.unwritten.app.R
import studio.unwritten.core.thumbnail.Rasterizer
import studio.unwritten.core.visual.*
import java.io.File
import java.io.FileOutputStream
import android.graphics.Paint as APaint
import android.graphics.Path as APath
import android.graphics.Shader as AShader

class BitmapImage(val bitmap: Bitmap) : Image {
    override val width get() = bitmap.width
    override val height get() = bitmap.height
}

/** Bundled typefaces (Inter + Caladea, SIL OFL) with platform fallbacks. */
class Typefaces(private val context: Context) {
    private fun load(id: Int, fallback: Typeface) = runCatching { ResourcesCompat.getFont(context, id) }.getOrNull() ?: fallback
    val sans = load(R.font.inter_regular, Typeface.SANS_SERIF)
    val sansBold = load(R.font.inter_bold, Typeface.DEFAULT_BOLD)
    val serif = load(R.font.caladea_regular, Typeface.SERIF)
    val serifBold = load(R.font.caladea_bold, Typeface.create(Typeface.SERIF, Typeface.BOLD))
    val serifItalic = load(R.font.caladea_italic, Typeface.create(Typeface.SERIF, Typeface.ITALIC))
    fun of(f: Font): Typeface = when (f.family) {
        FontFamily.SANS -> if (f.bold) sansBold else sans
        FontFamily.SERIF -> if (f.italic) serifItalic else if (f.bold) serifBold else serif
        FontFamily.MONO -> Typeface.MONOSPACE
    }
}

/** android.graphics implementation of the platform-neutral [Canvas2D]. Works on hardware canvases (encoder surface). */
class AndroidCanvas2D(private val canvas: Canvas, override val width: Int, override val height: Int, private val fonts: Typefaces) : Canvas2D {
    private val paint = APaint(APaint.ANTI_ALIAS_FLAG or APaint.FILTER_BITMAP_FLAG)
    private val rect = RectF()

    override fun save() { canvas.save() }
    override fun saveLayer(alpha: Float) { canvas.saveLayerAlpha(null, (alpha.coerceIn(0f, 1f) * 255).toInt()) }
    override fun restore() = canvas.restore()
    override fun translate(dx: Float, dy: Float) = canvas.translate(dx, dy)
    override fun scale(sx: Float, sy: Float) = canvas.scale(sx, sy)
    override fun rotate(degrees: Float) = canvas.rotate(degrees)
    override fun clipRect(l: Float, t: Float, r: Float, b: Float) { canvas.clipRect(l, t, r, b) }
    override fun clear(color: Int) = canvas.drawColor(color, PorterDuff.Mode.SRC)

    private fun applyAlpha(c: Int, a: Float): Int = (((c ushr 24) * a.coerceIn(0f, 1f)).toInt() shl 24) or (c and 0x00FFFFFF)

    private fun prep(p: Paint): APaint {
        paint.reset()
        paint.isAntiAlias = true
        paint.isFilterBitmap = true
        paint.style = if (p.style == PaintStyle.FILL) APaint.Style.FILL else APaint.Style.STROKE
        paint.strokeWidth = p.strokeWidth
        paint.strokeCap = if (p.roundCap) APaint.Cap.ROUND else APaint.Cap.BUTT
        paint.strokeJoin = APaint.Join.ROUND
        when (val s = p.shader) {
            null -> paint.color = applyAlpha(p.color, p.alpha)
            is Shader.Linear -> {
                paint.shader = LinearGradient(s.x0, s.y0, s.x1, s.y1, s.colors.map { applyAlpha(it, p.alpha) }.toIntArray(), s.stops, AShader.TileMode.CLAMP)
            }
            is Shader.Radial -> {
                paint.shader = RadialGradient(s.cx, s.cy, s.radius.coerceAtLeast(0.5f), s.colors.map { applyAlpha(it, p.alpha) }.toIntArray(), s.stops, AShader.TileMode.CLAMP)
            }
        }
        p.font?.let { f -> paint.typeface = fonts.of(f); paint.textSize = f.size }
        paint.textAlign = when (p.align) { Align.LEFT -> APaint.Align.LEFT; Align.CENTER -> APaint.Align.CENTER; Align.RIGHT -> APaint.Align.RIGHT }
        return paint
    }

    override fun drawRect(l: Float, t: Float, r: Float, b: Float, paint: Paint) = canvas.drawRect(l, t, r, b, prep(paint))
    override fun drawRoundRect(l: Float, t: Float, r: Float, b: Float, radius: Float, paint: Paint) = canvas.drawRoundRect(l, t, r, b, radius, radius, prep(paint))
    override fun drawOval(l: Float, t: Float, r: Float, b: Float, paint: Paint) = canvas.drawOval(l, t, r, b, prep(paint))
    override fun drawLine(x1: Float, y1: Float, x2: Float, y2: Float, paint: Paint) = canvas.drawLine(x1, y1, x2, y2, prep(paint.copy(style = PaintStyle.STROKE)))
    override fun drawPath(path: Path, paint: Paint) {
        val p = APath()
        for (op in path.ops) when (op) {
            is Path.Op.Move -> p.moveTo(op.x, op.y)
            is Path.Op.Line -> p.lineTo(op.x, op.y)
            is Path.Op.Quad -> p.quadTo(op.cx, op.cy, op.x, op.y)
            is Path.Op.Cubic -> p.cubicTo(op.c1x, op.c1y, op.c2x, op.c2y, op.x, op.y)
            Path.Op.Close -> p.close()
        }
        canvas.drawPath(p, prep(paint))
    }
    override fun drawText(text: String, x: Float, y: Float, paint: Paint) = canvas.drawText(text, x, y, prep(paint.copy(shader = null)))
    override fun measureText(text: String, paint: Paint): Float = prep(paint).measureText(text)
    override fun drawImage(image: Image, l: Float, t: Float, r: Float, b: Float, alpha: Float) {
        paint.reset(); paint.isFilterBitmap = true; paint.alpha = (alpha.coerceIn(0f, 1f) * 255).toInt()
        rect.set(l, t, r, b)
        canvas.drawBitmap((image as BitmapImage).bitmap, null, rect, paint)
    }
    override fun createImage(width: Int, height: Int, argb: IntArray): Image = BitmapImage(Bitmap.createBitmap(argb, width, height, Bitmap.Config.ARGB_8888))
    override fun loadImage(path: String): Image? = File(path).takeIf { it.exists() }?.let { BitmapFactory.decodeFile(it.absolutePath) }?.let { BitmapImage(it) }
    override fun loadImage(path: String, maxWidth: Int, maxHeight: Int): Image? {
        val f = File(path).takeIf { it.exists() } ?: return null
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.absolutePath, o)
        if (o.outWidth <= 0 || o.outHeight <= 0) return null
        val k = minOf(1.0, maxWidth.toDouble() / o.outWidth, maxHeight.toDouble() / o.outHeight)
        if (k >= 1.0) return loadImage(path)
        val p = HighQualityDecode.read(f, kotlin.math.ceil(maxOf(o.outWidth, o.outHeight) * k).toInt()) ?: return null
        return createImage(p.width, p.height, p.argb)
    }
}

class AndroidRasterizer(private val fonts: Typefaces) : Rasterizer {
    override fun render(width: Int, height: Int, draw: (Canvas2D) -> Unit): IntArray {
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        draw(AndroidCanvas2D(Canvas(bmp), width, height, fonts))
        val px = IntArray(width * height); bmp.getPixels(px, 0, width, 0, 0, width, height); bmp.recycle()
        return px
    }
    override fun savePng(argb: IntArray, width: Int, height: Int, out: File) {
        out.parentFile?.mkdirs()
        val bmp = Bitmap.createBitmap(argb, width, height, Bitmap.Config.ARGB_8888)
        FileOutputStream(out).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bmp.recycle()
    }
}
