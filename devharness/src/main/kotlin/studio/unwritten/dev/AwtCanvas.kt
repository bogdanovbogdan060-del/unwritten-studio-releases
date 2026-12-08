package studio.unwritten.dev

import studio.unwritten.core.thumbnail.Rasterizer
import studio.unwritten.core.visual.*
import java.awt.AlphaComposite
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Graphics2D
import java.awt.LinearGradientPaint
import java.awt.MultipleGradientPaint
import java.awt.RadialGradientPaint
import java.awt.RenderingHints
import java.awt.geom.*
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

class AwtImage(val img: BufferedImage) : Image { override val width get() = img.width; override val height get() = img.height }

/** Java2D implementation of [Canvas2D] used by the desktop harness (Android uses android.graphics.Canvas). */
class AwtCanvas(private val target: BufferedImage) : Canvas2D {
    override val width get() = target.width
    override val height get() = target.height

    private class Layer(val image: BufferedImage, val parent: Graphics2D, val alpha: Float)
    private var g: Graphics2D = prepare(target.createGraphics())
    private val stack = ArrayDeque<Pair<Graphics2D, Layer?>>()

    private fun prepare(gr: Graphics2D) = gr.apply {
        setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
        setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
        setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON)
        setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
    }

    override fun save() { stack.addLast(g to null); g = g.create() as Graphics2D }
    override fun saveLayer(alpha: Float) {
        val img = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
        val lg = prepare(img.createGraphics()); lg.transform = g.transform; lg.clip = g.clip
        stack.addLast(g to Layer(img, g, alpha)); g = lg
    }
    override fun restore() {
        val (prev, layer) = stack.removeLast()
        g.dispose()
        if (layer != null) {
            val pg = layer.parent.create() as Graphics2D
            pg.transform = AffineTransform(); pg.clip = null
            pg.composite = AlphaComposite.getInstance(AlphaComposite.SRC_OVER, layer.alpha.coerceIn(0f, 1f))
            pg.drawImage(layer.image, 0, 0, null); pg.dispose()
        }
        g = prev
    }
    override fun translate(dx: Float, dy: Float) = g.translate(dx.toDouble(), dy.toDouble())
    override fun scale(sx: Float, sy: Float) = g.scale(sx.toDouble(), sy.toDouble())
    override fun rotate(degrees: Float) = g.rotate(Math.toRadians(degrees.toDouble()))
    override fun clipRect(l: Float, t: Float, r: Float, b: Float) = g.clip(Rectangle2D.Float(l, t, r - l, b - t))
    override fun clear(color: Int) { val s = g.transform; g.transform = AffineTransform(); g.color = Color(color, true); g.fillRect(0, 0, width, height); g.transform = s }

    private fun color(c: Int, a: Float): Color { val alpha = (((c ushr 24) and 0xFF) * a).toInt().coerceIn(0, 255); return Color((c shr 16) and 0xFF, (c shr 8) and 0xFF, c and 0xFF, alpha) }

    private fun fixStops(stops: FloatArray): FloatArray {
        val out = stops.copyOf()
        for (i in 1 until out.size) if (out[i] <= out[i - 1]) out[i] = (out[i - 1] + 1e-4f).coerceAtMost(1f)
        if (out.size > 1 && out[out.lastIndex] <= out[out.lastIndex - 1]) out[out.lastIndex - 1] = out.last() - 1e-4f
        return out
    }

    private fun apply(p: Paint) {
        val sh = p.shader
        if (sh == null) g.color = color(p.color, p.alpha)
        else {
            val cols = (if (sh is Shader.Linear) sh.colors else (sh as Shader.Radial).colors).map { color(it, p.alpha) }.toTypedArray()
            when (sh) {
                is Shader.Linear -> {
                    val same = sh.x0 == sh.x1 && sh.y0 == sh.y1
                    g.paint = if (same) cols.first() else LinearGradientPaint(Point2D.Float(sh.x0, sh.y0), Point2D.Float(sh.x1, sh.y1), fixStops(sh.stops), cols, MultipleGradientPaint.CycleMethod.NO_CYCLE)
                }
                is Shader.Radial -> g.paint = if (sh.radius <= 0f) cols.first() else RadialGradientPaint(Point2D.Float(sh.cx, sh.cy), sh.radius, fixStops(sh.stops), cols)
            }
        }
        if (p.style == PaintStyle.STROKE) g.stroke = BasicStroke(p.strokeWidth, if (p.roundCap) BasicStroke.CAP_ROUND else BasicStroke.CAP_BUTT, BasicStroke.JOIN_ROUND)
    }

    private fun shape(s: java.awt.Shape, p: Paint) { apply(p); if (p.style == PaintStyle.FILL) g.fill(s) else g.draw(s) }

    override fun drawRect(l: Float, t: Float, r: Float, b: Float, paint: Paint) = shape(Rectangle2D.Float(l, t, r - l, b - t), paint)
    override fun drawRoundRect(l: Float, t: Float, r: Float, b: Float, radius: Float, paint: Paint) = shape(RoundRectangle2D.Float(l, t, r - l, b - t, radius * 2, radius * 2), paint)
    override fun drawOval(l: Float, t: Float, r: Float, b: Float, paint: Paint) = shape(Ellipse2D.Float(l, t, r - l, b - t), paint)
    override fun drawLine(x1: Float, y1: Float, x2: Float, y2: Float, paint: Paint) { apply(paint.copy(style = PaintStyle.STROKE)); g.draw(Line2D.Float(x1, y1, x2, y2)) }
    override fun drawPath(path: Path, paint: Paint) {
        val p = Path2D.Float()
        for (op in path.ops) when (op) {
            is Path.Op.Move -> p.moveTo(op.x, op.y)
            is Path.Op.Line -> p.lineTo(op.x, op.y)
            is Path.Op.Quad -> p.quadTo(op.cx, op.cy, op.x, op.y)
            is Path.Op.Cubic -> p.curveTo(op.c1x, op.c1y, op.c2x, op.c2y, op.x, op.y)
            Path.Op.Close -> p.closePath()
        }
        shape(p, paint)
    }

    companion object {
        private val fontCache = HashMap<Font, java.awt.Font>()
        fun awtFont(f: Font): java.awt.Font = fontCache.getOrPut(f) {
            val family = when (f.family) { FontFamily.SERIF -> "Caladea"; FontFamily.SANS -> "Inter"; FontFamily.MONO -> "JetBrains Mono" }
            val style = (if (f.bold) java.awt.Font.BOLD else 0) or (if (f.italic) java.awt.Font.ITALIC else 0)
            java.awt.Font(family, style, 1).deriveFont(f.size)
        }
    }

    override fun drawText(text: String, x: Float, y: Float, paint: Paint) {
        val f = awtFont(paint.font ?: Font(FontFamily.SANS, 24f))
        g.font = f; apply(paint.copy(shader = null))
        val w = g.getFontMetrics(f).stringWidth(text).toFloat().let { g.font.getStringBounds(text, g.fontRenderContext).width.toFloat() }
        val dx = when (paint.align) { Align.LEFT -> 0f; Align.CENTER -> -w / 2; Align.RIGHT -> -w }
        g.drawString(text, x + dx, y)
    }
    override fun measureText(text: String, paint: Paint): Float {
        val f = awtFont(paint.font ?: Font(FontFamily.SANS, 24f))
        return f.getStringBounds(text, g.fontRenderContext).width.toFloat()
    }
    override fun drawImage(image: Image, l: Float, t: Float, r: Float, b: Float, alpha: Float) {
        val img = (image as AwtImage).img
        val old = g.composite
        if (alpha < 1f) g.composite = AlphaComposite.getInstance(AlphaComposite.SRC_OVER, alpha)
        g.drawImage(img, AffineTransform(((r - l) / img.width).toDouble(), 0.0, 0.0, ((b - t) / img.height).toDouble(), l.toDouble(), t.toDouble()), null)
        g.composite = old
    }
    override fun createImage(width: Int, height: Int, argb: IntArray): Image = AwtImage(BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB).apply { setRGB(0, 0, width, height, argb, 0, width) })
    override fun loadImage(path: String): Image? = File(path).takeIf { it.exists() }?.let { ImageIO.read(it) }?.let { AwtImage(it) }
    override fun loadImage(path: String, maxWidth: Int, maxHeight: Int): Image? {
        val img = File(path).takeIf { it.exists() }?.let { ImageIO.read(it) } ?: return null
        val k = minOf(1.0, maxWidth.toDouble() / img.width, maxHeight.toDouble() / img.height)
        if (k >= 1.0) return AwtImage(img)
        val src = studio.unwritten.core.character.Pixels(img.width, img.height, img.getRGB(0, 0, img.width, img.height, null, 0, img.width))
        val p = studio.unwritten.core.character.Resample.downscale(src, kotlin.math.ceil(maxOf(img.width, img.height) * k).toInt())
        return createImage(p.width, p.height, p.argb)
    }

    fun dispose() { while (stack.isNotEmpty()) restore(); g.dispose() }
}

class AwtRasterizer : Rasterizer {
    override fun render(width: Int, height: Int, draw: (Canvas2D) -> Unit): IntArray {
        val img = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
        val c = AwtCanvas(img); draw(c); c.dispose()
        return img.getRGB(0, 0, width, height, null, 0, width)
    }
    override fun savePng(argb: IntArray, width: Int, height: Int, out: File) {
        val img = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB); img.setRGB(0, 0, width, height, argb, 0, width)
        out.parentFile.mkdirs(); ImageIO.write(img, "png", out)
    }
}
