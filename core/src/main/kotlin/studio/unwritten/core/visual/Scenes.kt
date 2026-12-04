package studio.unwritten.core.visual

import studio.unwritten.core.character.Presenter
import studio.unwritten.core.model.*
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

class RenderContext(
    val character: Presenter,
    /** Narration energy 0..1 at an absolute time (drives the presenter's eye glow). */
    val voiceEnergy: (Double) -> Float,
    val seed: Int = 7,
) {
    private val images = HashMap<String, Image?>()
    fun image(c: Canvas2D, path: String): Image? = images.getOrPut(path) { runCatching { c.loadImage(path) }.getOrNull() }
}

/** Draws every visual format. All coordinates are in a 1920×1080 reference space. */
object SceneRenderer {
    const val W = 1920f
    const val H = 1080f

    private fun serif(size: Float, bold: Boolean = false, italic: Boolean = false) = Font(FontFamily.SERIF, size, bold, italic)
    private fun sans(size: Float, bold: Boolean = false) = Font(FontFamily.SANS, size, bold)
    private fun mono(size: Float) = Font(FontFamily.MONO, size)
    private fun text(color: Int, font: Font, align: Align = Align.LEFT, alpha: Float = 1f) = Paint(color = color, font = font, align = align, alpha = alpha)

    fun draw(c: Canvas2D, scene: Scene, t: Double, absT: Double, ctx: RenderContext) {
        val d = scene.durationSec
        when (val s = scene.spec) {
            is SceneSpec.Title -> title(c, s, t, d, scene.chapterIndex)
            is SceneSpec.Kinetic -> kinetic(c, s, t, d)
            is SceneSpec.BigNumber -> bigNumber(c, s, t, d)
            is SceneSpec.Bars -> bars(c, s, t, d)
            is SceneSpec.Line -> line(c, s, t, d)
            is SceneSpec.Timeline -> timeline(c, s, t, d)
            is SceneSpec.MapScene -> map(c, s, t, d)
            is SceneSpec.Document -> document(c, s, t, d)
            is SceneSpec.Quote -> quote(c, s, t, d)
            is SceneSpec.Network -> network(c, s, t, d)
            is SceneSpec.Comparison -> comparison(c, s, t, d)
            is SceneSpec.Character -> character(c, s, t, absT, ctx, scene.id.hashCode())
            is SceneSpec.Illustration -> illustration(c, s, t, d, ctx)
            is SceneSpec.Broll -> broll(c, s.kind, t, d, s.caption, scene.id.hashCode())
            is SceneSpec.Bullets -> bullets(c, s, t, d)
        }
    }

    // ------------------------------------------------------------------ shared
    fun studioBackground(c: Canvas2D, t: Double, seed: Int, grid: Boolean = false) {
        c.drawRect(0f, 0f, W, H, Paint(shader = Shader.Radial(W * 0.55f, H * 0.42f, W * 0.75f, intArrayOf(0xFF1C1B20.toInt(), Colors.INK, 0xFF040405.toInt()), floatArrayOf(0f, 0.6f, 1f))))
        if (grid) {
            val gp = Paint(color = Colors.GOLD, style = PaintStyle.STROKE, strokeWidth = 1f, alpha = 0.05f)
            var x = ((t * 6) % 80).toFloat(); while (x < W) { c.drawLine(x, 0f, x, H, gp); x += 80f }
            var y = 0f; while (y < H) { c.drawLine(0f, y, W, y, gp); y += 80f }
        }
        dust(c, t, seed, 26)
    }

    fun dust(c: Canvas2D, t: Double, seed: Int, n: Int) {
        for (i in 0 until n) {
            val sx = Noise.hash(i, 1, seed) * W; val sy = Noise.hash(i, 2, seed) * H
            val sp = 6 + Noise.hash(i, 3, seed) * 18
            val x = (sx + t * sp).toFloat() % W; val y = (sy - t * sp * 0.6).toFloat().let { ((it % H) + H) % H }
            val r = 1.2f + Noise.hash(i, 4, seed) * 2.6f
            val a = 0.12f + 0.25f * Ease.pulse(t + i, 0.15 + Noise.hash(i, 5, seed) * 0.2).toFloat()
            c.drawCircle(x, y, r, Paint(color = Colors.GOLD_LIGHT, alpha = a))
        }
    }

    fun sourceLabel(c: Canvas2D, label: String, t: Double) {
        if (label.isBlank()) return
        val a = Ease.outCubic(Ease.window(t, 0.6, 0.6)).toFloat()
        val p = text(Colors.MUTED, sans(22f), Align.RIGHT, alpha = a)
        val txt = "SOURCE  ·  ${label.uppercase()}"
        val w = c.measureText(txt, p)
        c.drawRect(W - 60f - w - 18f, 132f, W - 60f - w - 14f, 158f, Paint(color = Colors.GOLD, alpha = a))
        c.drawText(txt, W - 60f, 153f, p)
    }

    private fun heading(c: Canvas2D, title: String, t: Double, y: Float = 150f) {
        val a = Ease.outCubic(Ease.window(t, 0.1, 0.6)).toFloat()
        val (p, lines) = TextLayout.fit(c, title, text(Colors.IVORY, serif(58f, bold = true), alpha = a), W - 240f, 1, 34f)
        c.drawText(lines.first(), 120f, y + (1 - a) * 20, p)
        c.drawRect(120f, y + 26, 120f + 180f * a, y + 30, Paint(color = Colors.GOLD))
    }

    // ------------------------------------------------------------------ formats
    private fun title(c: Canvas2D, s: SceneSpec.Title, t: Double, d: Double, chapter: Int) {
        studioBackground(c, t, 11)
        val big = if (chapter > 0) "%02d".format(chapter) else ""
        if (big.isNotEmpty()) c.drawText(big, W - 140f, H - 90f, text(Colors.GOLD, serif(520f, bold = true), Align.RIGHT, 0.06f))
        val a = Ease.outCubic(Ease.window(t, 0.2, 0.9)).toFloat()
        val k = text(Colors.GOLD, sans(30f, bold = true), Align.CENTER, a)
        c.drawText(s.kicker.uppercase().toCharArray().joinToString(" "), W / 2, 430f, k)
        val (tp, lines) = TextLayout.fit(c, s.title, text(Colors.IVORY, serif(112f, bold = true), Align.CENTER), W - 300f, 2, 60f)
        val lh = tp.font!!.size * 1.12f
        lines.forEachIndexed { i, l ->
            val la = Ease.outCubic(Ease.window(t, 0.45 + i * 0.18, 0.9)).toFloat()
            c.drawText(l, W / 2, 560f + i * lh + (1 - la) * 30f, tp.withAlpha(la))
        }
        val g = Ease.inOutCubic(Ease.window(t, 0.8, 1.0)).toFloat()
        val ly = 560f + lines.size * lh - lh * 0.35f
        c.drawRect(W / 2 - 220f * g, ly, W / 2 + 220f * g, ly + 4f, Paint(color = Colors.GOLD))
        val out = Ease.window(t, d - 0.5, 0.5).toFloat()
        if (out > 0) c.drawRect(0f, 0f, W, H, Paint(color = Colors.BLACK, alpha = out * 0.3f))
    }

    private fun kinetic(c: Canvas2D, s: SceneSpec.Kinetic, t: Double, d: Double) {
        studioBackground(c, t, 23)
        val base = text(Colors.IVORY, serif(84f, bold = true), Align.LEFT)
        val (p, lines) = TextLayout.fit(c, s.text, base, W - 360f, 4, 44f)
        val words = lines.map { it.split(' ') }
        val total = words.sumOf { it.size }.coerceAtLeast(1)
        val revealSpan = min(d * 0.55, 0.28 * total)
        val lh = p.font!!.size * 1.22f
        var y = H / 2 - (lines.size - 1) * lh / 2 + p.font.size * 0.3f
        var idx = 0
        val emph = s.emphasis.map { it.lowercase().trim('.', ',', '"') }.toSet()
        for (lw in words) {
            val lineW = c.measureText(lw.joinToString(" "), p)
            var x = W / 2 - lineW / 2
            for (w in lw) {
                val wa = Ease.outCubic(Ease.window(t, 0.15 + revealSpan * idx / total, 0.45)).toFloat()
                val clean = w.lowercase().trim('.', ',', '"', '“', '”', '?', '!', ':', ';')
                val isEm = clean in emph
                val wp = p.copy(color = if (isEm) Colors.GOLD_LIGHT else Colors.IVORY).withAlpha(wa)
                c.drawText(w, x, y + (1 - wa) * 24f, wp)
                if (isEm && wa > 0.9f) {
                    val ww = c.measureText(w, p)
                    val ug = Ease.outCubic(Ease.window(t, 0.15 + revealSpan * idx / total + 0.3, 0.4)).toFloat()
                    c.drawRect(x, y + 14f, x + ww * ug, y + 19f, Paint(color = Colors.GOLD, alpha = 0.9f))
                }
                x += c.measureText("$w ", p); idx++
            }
            y += lh
        }
    }

    private fun bigNumber(c: Canvas2D, s: SceneSpec.BigNumber, t: Double, d: Double) {
        studioBackground(c, t, 31, grid = true)
        val k = Ease.outExpo(Ease.window(t, 0.25, 1.8))
        val v = s.value * k
        val str = s.prefix + (if (s.decimals == 0) "%,.0f".format(v) else "%,.${s.decimals}f".format(v)) + s.suffix
        val glow = Paint(shader = Shader.Radial(W / 2, 470f, 700f, intArrayOf(Colors.withAlpha(Colors.GOLD, 0.18f), Colors.TRANSPARENT), floatArrayOf(0f, 1f)))
        c.drawRect(0f, 0f, W, H, glow)
        val (p, _) = TextLayout.fit(c, s.prefix + "%,.${s.decimals}f".format(s.value) + s.suffix, text(Colors.GOLD_LIGHT, serif(230f, bold = true), Align.CENTER), W - 200f, 1, 90f)
        c.drawText(str, W / 2, 560f, p)
        val la = Ease.outCubic(Ease.window(t, 1.2, 0.8)).toFloat()
        val (lp, lines) = TextLayout.fit(c, s.label, text(Colors.IVORY, sans(46f), Align.CENTER, la), W - 400f, 2, 28f)
        lines.forEachIndexed { i, l -> c.drawText(l, W / 2, 670f + i * lp.font!!.size * 1.3f, lp) }
        sourceLabel(c, s.sourceLabel, t)
    }

    private fun axisFrame(c: Canvas2D, l: Float, tp: Float, r: Float, b: Float, maxV: Double, unit: String, a: Float) {
        val gp = Paint(color = Colors.MUTED, style = PaintStyle.STROKE, strokeWidth = 1.5f, alpha = 0.35f * a)
        for (i in 0..4) {
            val y = b - (b - tp) * i / 4f
            c.drawLine(l, y, r, y, gp)
            c.drawText(TextLayout.formatValue(maxV * i / 4, 1), l - 18f, y + 9f, text(Colors.MUTED, sans(24f), Align.RIGHT, a))
        }
        if (unit.isNotBlank()) c.drawText(unit, l - 18f, tp - 30f, text(Colors.GOLD, sans(22f, bold = true), Align.RIGHT, a))
    }

    private fun niceMax(v: Double): Double {
        if (v <= 0) return 1.0
        val mag = Math.pow(10.0, kotlin.math.floor(kotlin.math.log10(v)))
        val n = v / mag
        return (if (n <= 1) 1.0 else if (n <= 2) 2.0 else if (n <= 2.5) 2.5 else if (n <= 5) 5.0 else 10.0) * mag
    }

    private fun bars(c: Canvas2D, s: SceneSpec.Bars, t: Double, d: Double) {
        studioBackground(c, t, 41, grid = true)
        heading(c, s.title, t)
        val l = 240f; val r = W - 140f; val tp = 270f; val b = 800f
        val maxV = niceMax(s.points.maxOfOrNull { it.value } ?: 1.0)
        val a = Ease.outCubic(Ease.window(t, 0.2, 0.6)).toFloat()
        axisFrame(c, l, tp, r, b, maxV, s.unit, a)
        val n = s.points.size.coerceAtLeast(1)
        val slot = (r - l) / n; val bw = slot * 0.58f
        s.points.forEachIndexed { i, pnt ->
            val g = Ease.outCubic(Ease.window(t, 0.5 + i * 0.18, 1.1)).toFloat()
            val h = ((pnt.value / maxV) * (b - tp)).toFloat() * g
            val x = l + slot * i + (slot - bw) / 2
            val hl = i == s.highlightIndex || (s.highlightIndex < 0 && i == s.points.lastIndex)
            val col = if (pnt.value < 0) Colors.RED else if (hl) Colors.GOLD else Colors.lerp(Colors.GOLD_DEEP, Colors.GRAPHITE, 0.35f)
            c.drawRect(x, b - h, x + bw, b, Paint(shader = Shader.Linear(0f, b - h, 0f, b, intArrayOf(Colors.lerp(col, Colors.WHITE, 0.15f), col), floatArrayOf(0f, 1f))))
            c.drawText(pnt.label, x + bw / 2, b + 44f, text(Colors.IVORY, sans(26f), Align.CENTER, a))
            if (g > 0.6f) c.drawText(TextLayout.formatValue(pnt.value), x + bw / 2, b - h - 16f, text(if (hl) Colors.GOLD_LIGHT else Colors.IVORY, sans(28f, bold = hl), Align.CENTER, (g - 0.6f) / 0.4f))
        }
        sourceLabel(c, s.sourceLabel, t)
    }

    private fun line(c: Canvas2D, s: SceneSpec.Line, t: Double, d: Double) {
        studioBackground(c, t, 43, grid = true)
        heading(c, s.title, t)
        if (s.points.size < 2) return
        val l = 240f; val r = W - 160f; val tp = 270f; val b = 800f
        val maxV = niceMax(s.points.maxOf { it.value }); val minV = min(0.0, s.points.minOf { it.value })
        val a = Ease.outCubic(Ease.window(t, 0.2, 0.6)).toFloat()
        axisFrame(c, l, tp, r, b, maxV, s.unit, a)
        val prog = Ease.inOutCubic(Ease.window(t, 0.6, max(1.5, d * 0.5)))
        fun px(i: Int) = l + (r - l) * i / (s.points.size - 1)
        fun py(v: Double) = (b - (v - minV) / (maxV - minV) * (b - tp)).toFloat()
        val upto = prog * (s.points.size - 1)
        val path = Path(); val area = Path().moveTo(px(0), b)
        var lastX = px(0); var lastY = py(s.points[0].value)
        path.moveTo(lastX, lastY); area.lineTo(lastX, lastY)
        for (i in 1 until s.points.size) {
            if (i - 1 > upto) break
            val f = (upto - (i - 1)).coerceAtMost(1.0)
            val x = px(i - 1) + (px(i) - px(i - 1)) * f.toFloat()
            val y = py(s.points[i - 1].value + (s.points[i].value - s.points[i - 1].value) * f)
            path.lineTo(x, y); area.lineTo(x, y); lastX = x; lastY = y
        }
        area.lineTo(lastX, b).close()
        c.drawPath(area, Paint(shader = Shader.Linear(0f, tp, 0f, b, intArrayOf(Colors.withAlpha(Colors.GOLD, 0.35f), Colors.TRANSPARENT), floatArrayOf(0f, 1f))))
        c.drawPath(path, Paint(color = Colors.GOLD_LIGHT, style = PaintStyle.STROKE, strokeWidth = 6f))
        s.points.forEachIndexed { i, p ->
            if (i <= upto + 0.001) {
                c.drawCircle(px(i), py(p.value), 8f, Paint(color = Colors.GOLD))
                if (s.points.size <= 12 || i % 2 == 0) c.drawText(p.label, px(i), b + 44f, text(Colors.IVORY, sans(24f), Align.CENTER, a))
            }
        }
        c.drawCircle(lastX, lastY, 18f + 6f * Ease.pulse(t, 1.2).toFloat(), Paint(color = Colors.GOLD, alpha = 0.25f))
        if (prog >= 0.999) {
            val lp = s.points.last()
            c.drawText(TextLayout.formatValue(lp.value), px(s.points.lastIndex) - 20f, py(lp.value) - 30f, text(Colors.GOLD_LIGHT, sans(40f, bold = true), Align.RIGHT))
        }
        sourceLabel(c, s.sourceLabel, t)
    }

    private fun timeline(c: Canvas2D, s: SceneSpec.Timeline, t: Double, d: Double) {
        studioBackground(c, t, 47)
        val ev = s.events
        if (ev.isEmpty()) return
        val spacing = 420f
        val focus = s.focusIndex.coerceIn(0, ev.lastIndex)
        val startFocus = (focus - 1).coerceAtLeast(0)
        val cam = startFocus + (focus - startFocus) * Ease.inOutCubic(Ease.window(t, 0.4, max(1.0, d * 0.45)))
        val ox = W / 2 - cam.toFloat() * spacing
        val y = 560f
        val lineA = Ease.outCubic(Ease.window(t, 0.0, 0.8)).toFloat()
        c.drawRect(0f, y - 2f, W * lineA, y + 2f, Paint(color = Colors.GOLD_DEEP))
        ev.forEachIndexed { i, e ->
            val x = ox + i * spacing
            if (x < -300 || x > W + 300) return@forEachIndexed
            val isF = i == focus
            val a = Ease.outCubic(Ease.window(t, 0.2 + 0.12 * kotlin.math.abs(i - startFocus), 0.6)).toFloat()
            val r = if (isF) 16f + 4f * Ease.pulse(t, 0.8).toFloat() else 9f
            c.drawCircle(x, y, r, Paint(color = if (isF) Colors.GOLD_LIGHT else Colors.GOLD, alpha = a))
            if (isF) c.drawCircle(x, y, 44f, Paint(color = Colors.GOLD, style = PaintStyle.STROKE, strokeWidth = 2f, alpha = 0.4f * a))
            val up = i % 2 == 0
            c.drawLine(x, y + (if (up) -r else r), x, y + (if (up) -90f else 90f), Paint(color = Colors.GOLD, strokeWidth = 2f, style = PaintStyle.STROKE, alpha = 0.6f * a))
            val dateP = text(if (isF) Colors.GOLD_LIGHT else Colors.GOLD, serif(if (isF) 56f else 40f, bold = true), Align.CENTER, a)
            val lblP = text(Colors.IVORY, sans(if (isF) 30f else 25f), Align.CENTER, a * if (isF) 1f else 0.75f)
            val lines = TextLayout.wrap(c, e.label, lblP, 360f).take(3)
            if (up) {
                c.drawText(e.date, x, y - 110f, dateP)
                lines.forEachIndexed { k, l -> c.drawText(l, x, y - 160f - (lines.size - 1 - k) * 36f, lblP) }
            } else {
                c.drawText(e.date, x, y + 150f, dateP)
                lines.forEachIndexed { k, l -> c.drawText(l, x, y + 196f + k * 36f, lblP) }
            }
        }
    }

    private fun map(c: Canvas2D, s: SceneSpec.MapScene, t: Double, d: Double) {
        c.drawRect(0f, 0f, W, H, Paint(shader = Shader.Radial(W / 2, H / 2, W * 0.7f, intArrayOf(0xFF121318.toInt(), 0xFF050506.toInt()), floatArrayOf(0f, 1f))))
        val pts = s.places.mapNotNull { MapData.lookup(it)?.let { ll -> it to ll } }
        // view: fit places (with padding), else whole world
        var lon0 = -170f; var lon1 = 190f; var lat0 = -58f; var lat1 = 80f
        if (pts.isNotEmpty()) {
            val minLon = pts.minOf { it.second.first }; val maxLon = pts.maxOf { it.second.first }
            val minLat = pts.minOf { it.second.second }; val maxLat = pts.maxOf { it.second.second }
            val spanLon = max(40f, (maxLon - minLon) * 1.6f); val spanLat = max(spanLon * H / W, (maxLat - minLat) * 1.6f)
            val cLon = (minLon + maxLon) / 2; val cLat = (minLat + maxLat) / 2
            val zoom = Ease.inOutCubic(Ease.window(t, 0.2, max(1.5, d * 0.4))).toFloat()
            fun lerp(a: Float, b: Float) = a + (b - a) * zoom
            val tl0 = cLon - spanLon / 2; val tl1 = cLon + spanLon / 2; val tt0 = cLat - spanLat / 2; val tt1 = cLat + spanLat / 2
            lon0 = lerp(-170f, tl0); lon1 = lerp(190f, tl1); lat0 = lerp(-58f, tt0); lat1 = lerp(80f, tt1)
        }
        fun x(lon: Float) = (lon - lon0) / (lon1 - lon0) * W
        fun y(lat: Float) = (lat1 - lat) / (lat1 - lat0) * H
        val land = Paint(color = 0xFF1E1F25.toInt()); val coast = Paint(color = Colors.GOLD, style = PaintStyle.STROKE, strokeWidth = 1.6f, alpha = 0.45f)
        for (poly in MapData.continents) {
            val path = Path.polygon(poly.map { (lo, la) -> x(lo) to y(la) })
            c.drawPath(path, land); c.drawPath(path, coast)
        }
        // graticule
        val gp = Paint(color = Colors.GOLD, style = PaintStyle.STROKE, strokeWidth = 1f, alpha = 0.06f)
        var lo = -180f; while (lo <= 180f) { c.drawLine(x(lo), 0f, x(lo), H, gp); lo += 15f }
        var la = -60f; while (la <= 80f) { c.drawLine(0f, y(la), W, y(la), gp); la += 15f }
        // arcs between consecutive places
        for (i in 1 until pts.size) {
            val (ax, ay) = pts[i - 1].second.let { x(it.first) to y(it.second) }
            val (bx, by) = pts[i].second.let { x(it.first) to y(it.second) }
            val g = Ease.inOutCubic(Ease.window(t, 1.0 + i * 0.5, 1.0)).toFloat()
            if (g <= 0f) continue
            val mx = (ax + bx) / 2; val my = min(ay, by) - kotlin.math.abs(bx - ax) * 0.25f - 40f
            val path = Path().moveTo(ax, ay)
            val steps = 24
            for (k in 1..(steps * g).toInt()) {
                val u = k.toFloat() / steps
                val qx = (1 - u) * (1 - u) * ax + 2 * (1 - u) * u * mx + u * u * bx
                val qy = (1 - u) * (1 - u) * ay + 2 * (1 - u) * u * my + u * u * by
                path.lineTo(qx, qy)
            }
            c.drawPath(path, Paint(color = Colors.GOLD_LIGHT, style = PaintStyle.STROKE, strokeWidth = 3f, alpha = 0.85f))
        }
        pts.forEachIndexed { i, (name, ll) ->
            val a = Ease.outBack(Ease.window(t, 0.6 + i * 0.45, 0.5)).toFloat().coerceIn(0f, 1.2f)
            if (a <= 0f) return@forEachIndexed
            val px = x(ll.first); val py = y(ll.second)
            val ring = ((t * 0.8 + i * 0.3) % 1.0).toFloat()
            c.drawCircle(px, py, 12f + ring * 46f, Paint(color = Colors.GOLD, style = PaintStyle.STROKE, strokeWidth = 2f, alpha = (1 - ring) * 0.6f))
            c.drawCircle(px, py, 11f * a, Paint(color = Colors.GOLD_LIGHT))
            val lp = text(Colors.IVORY, sans(32f, bold = true), Align.LEFT, a.coerceAtMost(1f))
            c.drawRoundRect(px + 22f, py - 30f, px + 40f + c.measureText(name.uppercase(), lp), py + 14f, 6f, Paint(color = Colors.BLACK, alpha = 0.55f * a.coerceAtMost(1f)))
            c.drawText(name.uppercase(), px + 30f, py + 2f, lp)
        }
        if (s.title.isNotBlank()) heading(c, s.title, t, 120f)
    }

    private fun document(c: Canvas2D, s: SceneSpec.Document, t: Double, d: Double) {
        studioBackground(c, t, 53)
        val enter = Ease.outCubic(Ease.window(t, 0.0, 0.9)).toFloat()
        c.save()
        c.translate(W / 2, H / 2 - 40f + (1 - enter) * 120f)
        c.rotate(-2.2f + (1 - enter) * -4f)
        val pw = 1180f; val ph = 860f
        c.drawRect(-pw / 2 + 18f, -ph / 2 + 24f, pw / 2 + 18f, ph / 2 + 24f, Paint(color = Colors.BLACK, alpha = 0.5f))
        c.drawRect(-pw / 2, -ph / 2, pw / 2, ph / 2, Paint(shader = Shader.Linear(0f, -ph / 2, 0f, ph / 2, intArrayOf(Colors.PAPER, 0xFFD9D0BA.toInt()), floatArrayOf(0f, 1f))))
        val ink = 0xFF2A2620.toInt()
        val hp = text(ink, serif(40f, bold = true), Align.CENTER)
        TextLayout.fit(c, s.header, hp, pw - 160f, 2, 26f).let { (p, lines) -> lines.forEachIndexed { i, l -> c.drawText(l, 0f, -ph / 2 + 100f + i * 48f, p) } }
        c.drawRect(-pw / 2 + 80f, -ph / 2 + 160f, pw / 2 - 80f, -ph / 2 + 163f, Paint(color = ink, alpha = 0.6f))
        val bp = text(ink, serif(31f), Align.LEFT)
        var y = -ph / 2 + 230f
        val body = s.lines.flatMap { TextLayout.wrap(c, it, bp, pw - 170f) }.take(12)
        val hl = s.highlight.lowercase()
        for (l in body) {
            val isHl = hl.isNotBlank() && (hl.contains(l.lowercase().trim().take(30)) || l.lowercase().contains(hl.take(30)))
            if (isHl) {
                val g = Ease.inOutCubic(Ease.window(t, 1.3, 0.9)).toFloat()
                val wv = c.measureText(l, bp)
                c.drawRect(-pw / 2 + 80f, y - 30f, -pw / 2 + 80f + wv * g, y + 10f, Paint(color = Colors.GOLD_LIGHT, alpha = 0.75f))
            }
            c.drawText(l, -pw / 2 + 85f, y, bp.copy(alpha = if (isHl) 1f else 0.82f))
            y += 46f
        }
        if (s.stamp.isNotBlank()) {
            val sg = Ease.outBack(Ease.window(t, 2.0, 0.35)).toFloat()
            if (sg > 0) {
                c.save(); c.translate(pw / 2 - 250f, ph / 2 - 120f); c.rotate(-12f); c.scale(2f - sg, 2f - sg)
                val sp = text(Colors.RED, sans(46f, bold = true), Align.CENTER, min(1f, sg))
                val sw = c.measureText(s.stamp.uppercase(), sp) + 50f
                c.drawRoundRect(-sw / 2, -50f, sw / 2, 24f, 10f, Paint(color = Colors.RED, style = PaintStyle.STROKE, strokeWidth = 6f, alpha = min(1f, sg)))
                c.drawText(s.stamp.uppercase(), 0f, 4f, sp)
                c.restore()
            }
        }
        c.restore()
        sourceLabel(c, s.sourceLabel, t)
    }

    private fun quote(c: Canvas2D, s: SceneSpec.Quote, t: Double, d: Double) {
        studioBackground(c, t, 59)
        c.drawText("“", 190f, 420f, text(Colors.GOLD, serif(360f, bold = true), Align.LEFT, 0.85f))
        val (p, lines) = TextLayout.fit(c, s.text, text(Colors.IVORY, serif(64f, italic = true), Align.LEFT), W - 560f, 5, 36f)
        val lh = p.font!!.size * 1.3f
        val top = H / 2 - (lines.size - 1) * lh / 2
        lines.forEachIndexed { i, l ->
            val a = Ease.outCubic(Ease.window(t, 0.3 + i * 0.35, 0.8)).toFloat()
            c.drawText(l, 330f, top + i * lh + (1 - a) * 16f, p.withAlpha(a))
        }
        val aa = Ease.outCubic(Ease.window(t, 0.6 + lines.size * 0.35, 0.8)).toFloat()
        c.drawRect(330f, top + lines.size * lh - 6f, 330f + 80f * aa, top + lines.size * lh - 2f, Paint(color = Colors.GOLD))
        c.drawText("— ${s.attribution}", 330f, top + lines.size * lh + 52f, text(Colors.GOLD_LIGHT, sans(34f), alpha = aa))
    }

    private fun network(c: Canvas2D, s: SceneSpec.Network, t: Double, d: Double) {
        studioBackground(c, t, 61, grid = true)
        if (s.title.isNotBlank()) heading(c, s.title, t)
        val cx = W / 2; val cy = H / 2 + 60f
        val n = s.nodes.size.coerceAtLeast(1)
        val rad = 330f
        val rot = t * 2.0
        s.nodes.forEachIndexed { i, name ->
            val ang = Math.toRadians(-90.0 + 360.0 * i / n + rot)
            val x = cx + (cos(ang) * rad * 1.35).toFloat(); val y = cy + (sin(ang) * rad * 0.82).toFloat()
            val g = Ease.inOutCubic(Ease.window(t, 0.4 + i * 0.25, 0.7)).toFloat()
            c.drawLine(cx, cy, cx + (x - cx) * g, cy + (y - cy) * g, Paint(color = Colors.GOLD, style = PaintStyle.STROKE, strokeWidth = 2.5f, alpha = 0.6f))
            val pulse = ((t * 0.6 + i * 0.17) % 1.0).toFloat()
            if (g >= 1f) c.drawCircle(cx + (x - cx) * pulse, cy + (y - cy) * pulse, 5f, Paint(color = Colors.GOLD_LIGHT, alpha = 0.9f))
            val a = Ease.outBack(Ease.window(t, 0.8 + i * 0.25, 0.5)).toFloat().coerceIn(0f, 1.15f)
            if (a > 0) {
                val lp = text(Colors.IVORY, sans(28f, bold = true), Align.CENTER, min(1f, a))
                val (fp, lines) = TextLayout.fit(c, name, lp, 260f, 2, 20f)
                val bw = (lines.maxOf { c.measureText(it, fp) } + 44f) * a; val bh = (lines.size * 36f + 28f) * a
                c.drawRoundRect(x - bw / 2, y - bh / 2, x + bw / 2, y + bh / 2, 14f, Paint(color = 0xFF1A1A1F.toInt()))
                c.drawRoundRect(x - bw / 2, y - bh / 2, x + bw / 2, y + bh / 2, 14f, Paint(color = Colors.GOLD, style = PaintStyle.STROKE, strokeWidth = 2f))
                lines.forEachIndexed { k, l -> c.drawText(l, x, y - (lines.size - 1) * 18f + k * 36f + 10f, fp) }
            }
        }
        val ca = Ease.outBack(Ease.window(t, 0.1, 0.6)).toFloat().coerceIn(0f, 1.15f)
        c.drawCircle(cx, cy, 120f * ca, Paint(shader = Shader.Radial(cx, cy, 130f, intArrayOf(Colors.GOLD_LIGHT, Colors.GOLD_DEEP), floatArrayOf(0f, 1f))))
        val (cp, cl) = TextLayout.fit(c, s.center.uppercase(), text(Colors.INK, sans(30f, bold = true), Align.CENTER, min(1f, ca)), 200f, 2, 18f)
        cl.forEachIndexed { k, l -> c.drawText(l, cx, cy - (cl.size - 1) * 17f + k * 34f + 10f, cp) }
    }

    private fun comparison(c: Canvas2D, s: SceneSpec.Comparison, t: Double, d: Double) {
        studioBackground(c, t, 67)
        val split = Ease.inOutCubic(Ease.window(t, 0.1, 0.8)).toFloat()
        c.drawRect(W / 2 - 2f, H / 2 - 360f * split, W / 2 + 2f, H / 2 + 360f * split, Paint(color = Colors.GOLD))
        for ((i, pair) in listOf(s.leftTitle to s.leftValue, s.rightTitle to s.rightValue).withIndex()) {
            val cx = if (i == 0) W * 0.27f else W * 0.73f
            val a = Ease.outCubic(Ease.window(t, 0.5 + i * 0.5, 0.8)).toFloat()
            val (tp, tl) = TextLayout.fit(c, pair.first.uppercase(), text(Colors.MUTED, sans(34f, bold = true), Align.CENTER, a), 700f, 2, 22f)
            tl.forEachIndexed { k, l -> c.drawText(l, cx, 360f + k * 42f, tp) }
            val (vp, vl) = TextLayout.fit(c, pair.second, text(if (i == 1) Colors.GOLD_LIGHT else Colors.IVORY, serif(130f, bold = true), Align.CENTER, a), 780f, 2, 50f)
            vl.forEachIndexed { k, l -> c.drawText(l, cx, 560f + k * vp.font!!.size * 1.1f + (1 - a) * 30, vp) }
        }
        val ca = Ease.outCubic(Ease.window(t, 1.6, 0.8)).toFloat()
        val (cp, cl) = TextLayout.fit(c, s.caption, text(Colors.IVORY, sans(38f), Align.CENTER, ca), W - 400f, 2, 24f)
        cl.forEachIndexed { k, l -> c.drawText(l, W / 2, 800f + k * 48f, cp) }
    }

    private fun character(c: Canvas2D, s: SceneSpec.Character, t: Double, absT: Double, ctx: RenderContext, seed: Int) {
        // studio set: deep backdrop, gold rim spotlight
        c.drawRect(0f, 0f, W, H, Paint(shader = Shader.Radial(W * 0.68f, H * 0.35f, W * 0.7f, intArrayOf(0xFF2A2416.toInt(), 0xFF0D0C0E.toInt(), 0xFF030304.toInt()), floatArrayOf(0f, 0.5f, 1f))))
        // The faded "U" emblem belongs to the built-in presenter's set; a channel's own character gets a plain set.
        if (ctx.character is studio.unwritten.core.character.CharacterRenderer) {
            val u = Path().moveTo(W * 0.56f, 120f).lineTo(W * 0.56f, 640f).quadTo(W * 0.56f, 960f, W * 0.72f, 960f).quadTo(W * 0.88f, 960f, W * 0.88f, 640f).lineTo(W * 0.88f, 120f)
            c.drawPath(u, Paint(color = Colors.GOLD, style = PaintStyle.STROKE, strokeWidth = 90f, alpha = 0.05f))
        }
        dust(c, t, 71, 18)
        val hasPanel = s.sidePanel.isNotBlank()
        val anchor = if (hasPanel) W * 0.72f else W * 0.62f
        ctx.character.draw(c, s.pose, s.expression, s.framing, t, ctx.voiceEnergy(absT), anchor, seed)
        // floor glow
        c.drawRect(0f, H - 160f, W, H, Paint(shader = Shader.Linear(0f, H - 160f, 0f, H, intArrayOf(Colors.TRANSPARENT, Colors.withAlpha(Colors.BLACK, 0.7f)), floatArrayOf(0f, 1f))))
        if (hasPanel) {
            val a = Ease.outCubic(Ease.window(t, 0.5, 0.7)).toFloat()
            c.drawRoundRect(110f - (1 - a) * 60, 300f, 900f - (1 - a) * 60, 760f, 18f, Paint(color = 0xFF121216.toInt(), alpha = 0.9f * a))
            c.drawRect(110f - (1 - a) * 60, 300f, 116f - (1 - a) * 60, 760f, Paint(color = Colors.GOLD, alpha = a))
            val (pp, pl) = TextLayout.fit(c, s.sidePanel, text(Colors.IVORY, serif(50f, bold = true), Align.LEFT, a), 700f, 6, 28f)
            val lh = pp.font!!.size * 1.25f
            pl.forEachIndexed { k, l -> c.drawText(l, 160f - (1 - a) * 60, 530f - (pl.size - 1) * lh / 2 + k * lh, pp) }
        }
        if (s.caption.isNotBlank()) lowerThird(c, s.caption, t)
    }

    fun lowerThird(c: Canvas2D, caption: String, t: Double) {
        val a = Ease.outCubic(Ease.window(t, 0.8, 0.6)).toFloat()
        val p = text(Colors.IVORY, sans(34f, bold = true), alpha = a)
        val w = c.measureText(caption.uppercase(), p) + 70f
        c.drawRect(100f, 742f, 100f + w * a, 798f, Paint(color = Colors.BLACK, alpha = 0.7f))
        c.drawRect(100f, 742f, 106f, 798f, Paint(color = Colors.GOLD, alpha = a))
        c.drawText(caption.uppercase(), 132f, 782f, p)
    }

    private fun illustration(c: Canvas2D, s: SceneSpec.Illustration, t: Double, d: Double, ctx: RenderContext) {
        val img = ctx.image(c, s.assetPath)
        if (img == null) { broll(c, BrollKind.DATA_GRID, t, d, s.caption, 5); return }
        val k = Ease.inOutSine(t / d).toFloat()
        val scale = 1.06f + 0.08f * k
        val iw = W * scale; val ih = iw * img.height / img.width
        val ox = (W - iw) / 2 - 40f * k; val oy = (H - ih) / 2
        c.drawImage(img, ox, oy, ox + iw, oy + ih)
        c.drawRect(0f, 0f, W, H, Paint(shader = Shader.Linear(0f, H * 0.55f, 0f, H, intArrayOf(Colors.TRANSPARENT, Colors.withAlpha(Colors.BLACK, 0.75f)), floatArrayOf(0f, 1f))))
        if (s.caption.isNotBlank()) lowerThird(c, s.caption, t)
    }

    private fun bullets(c: Canvas2D, s: SceneSpec.Bullets, t: Double, d: Double) {
        studioBackground(c, t, 73)
        heading(c, s.title, t, 220f)
        var y = 360f
        s.items.take(5).forEachIndexed { i, item ->
            val a = Ease.outCubic(Ease.window(t, 0.5 + i * min(0.9, d * 0.5 / s.items.size), 0.6)).toFloat()
            c.drawRect(140f, y - 30f, 152f, y + 4f, Paint(color = Colors.GOLD, alpha = a))
            val (p, lines) = TextLayout.fit(c, item, text(Colors.IVORY, sans(44f), alpha = a), W - 420f, 2, 28f)
            lines.forEachIndexed { k, l -> c.drawText(l, 190f + (1 - a) * 40f, y + k * 52f, p) }
            y += 52f * lines.size + 54f
        }
    }

    // ------------------------------------------------------------------ procedural b-roll (animated, never static)
    fun broll(c: Canvas2D, kind: BrollKind, t: Double, d: Double, caption: String, seed: Int) {
        when (kind) {
            BrollKind.SKYLINE_NIGHT -> skyline(c, t, seed)
            BrollKind.TICKER_TAPE -> candles(c, t, seed)
            BrollKind.DATA_GRID -> dataGrid(c, t, seed)
            BrollKind.TRADING_FLOOR_LIGHTS -> bokeh(c, t, seed)
            BrollKind.PAPER_STORM -> paperStorm(c, t, seed)
            BrollKind.BOARDROOM -> boardroom(c, t, seed)
        }
        c.drawRect(0f, 0f, W, H, Paint(shader = Shader.Linear(0f, H * 0.6f, 0f, H, intArrayOf(Colors.TRANSPARENT, Colors.withAlpha(Colors.BLACK, 0.6f)), floatArrayOf(0f, 1f))))
        if (caption.isNotBlank()) lowerThird(c, caption, t)
    }

    private fun skyline(c: Canvas2D, t: Double, seed: Int) {
        c.drawRect(0f, 0f, W, H, Paint(shader = Shader.Linear(0f, 0f, 0f, H, intArrayOf(0xFF07070A.toInt(), 0xFF141320.toInt(), 0xFF2A2214.toInt()), floatArrayOf(0f, 0.6f, 1f))))
        c.drawCircle(W * 0.78f, H * 0.2f, 70f, Paint(shader = Shader.Radial(W * 0.78f, H * 0.2f, 260f, intArrayOf(Colors.withAlpha(Colors.IVORY, 0.55f), Colors.TRANSPARENT), floatArrayOf(0f, 1f))))
        for (layer in 0..2) {
            val depth = 0.35f + layer * 0.3f
            val drift = (t * 14 * depth).toFloat()
            val baseY = H * (0.62f + layer * 0.12f)
            val col = Colors.lerp(0xFF101018.toInt(), 0xFF050506.toInt(), layer / 2f)
            var x = -drift % 160f - 160f
            var i = 0
            while (x < W + 160f) {
                val bi = ((x + drift) / 160f).toInt() + layer * 1000
                val bw = 90f + Noise.hash(bi, 1, seed) * 110f
                val bh = (120f + Noise.hash(bi, 2, seed) * (380f - layer * 70f)) * (1.3f - layer * 0.2f)
                c.drawRect(x, baseY - bh, x + bw, H, Paint(color = col))
                if (layer < 2) {
                    var wy = baseY - bh + 20f
                    while (wy < baseY - 10f) {
                        var wx = x + 12f
                        while (wx < x + bw - 14f) {
                            val on = Noise.hash((wx * 7 + wy).toInt(), bi, seed) > 0.62f
                            val tw = Noise.smooth(t * 0.3 + wx * 0.01 + wy * 0.02, bi) > 0.2f
                            if (on && tw) c.drawRect(wx, wy, wx + 8f, wy + 12f, Paint(color = Colors.GOLD_LIGHT, alpha = 0.25f + 0.35f * (1 - layer * 0.5f)))
                            wx += 20f
                        }
                        wy += 28f
                    }
                }
                x += bw + 14f; i++
            }
        }
        c.drawRect(0f, H * 0.55f, W, H * 0.8f, Paint(shader = Shader.Linear(0f, H * 0.55f, 0f, H * 0.8f, intArrayOf(Colors.TRANSPARENT, Colors.withAlpha(0xFF3A3020.toInt(), 0.35f), Colors.TRANSPARENT), floatArrayOf(0f, 0.5f, 1f))))
    }

    private fun candles(c: Canvas2D, t: Double, seed: Int) {
        studioBackground(c, t, seed, grid = true)
        val cw = 34f; val gap = 14f
        val scroll = (t * 60).toFloat()
        val first = (scroll / (cw + gap)).toInt()
        var v = 0.0
        val cy = H * 0.5f
        for (k in 0 until 60) {
            val i = first + k
            // deterministic random walk evaluated from index (illustrative abstract motion, no figures shown)
            v = 0.0; for (j in maxOf(0, i - 30)..i) v += (Noise.hash(j, 9, seed) - 0.5) * 2
            val open = v; val close = v + (Noise.hash(i + 1, 9, seed) - 0.5) * 2
            val hi = max(open, close) + Noise.hash(i, 10, seed); val lo = min(open, close) - Noise.hash(i, 11, seed)
            val x = k * (cw + gap) - scroll % (cw + gap)
            fun y(q: Double) = (cy - q * 55).toFloat()
            val up = close >= open
            val col = if (up) Colors.GOLD else 0xFF6B5A38.toInt()
            c.drawLine(x + cw / 2, y(hi), x + cw / 2, y(lo), Paint(color = col, strokeWidth = 3f, style = PaintStyle.STROKE, alpha = 0.8f))
            c.drawRect(x, y(max(open, close)), x + cw, y(min(open, close)) + 2f, Paint(color = col, alpha = if (up) 0.9f else 0.6f))
        }
    }

    private fun dataGrid(c: Canvas2D, t: Double, seed: Int) {
        c.drawRect(0f, 0f, W, H, Paint(color = 0xFF050507.toInt()))
        val horizon = H * 0.42f
        val gp = Paint(color = Colors.GOLD, style = PaintStyle.STROKE, strokeWidth = 1.5f)
        for (i in -20..20) {
            val xb = W / 2 + i * 140f
            c.drawLine(W / 2 + i * 12f, horizon, xb + (xb - W / 2) * 2, H, gp.copy(alpha = 0.18f))
        }
        val off = (t * 0.4) % 1.0
        for (k in 0 until 18) {
            val z = (k + off) / 18.0
            val y = horizon + (H - horizon) * (z * z).toFloat()
            c.drawLine(0f, y, W, y, gp.copy(alpha = (0.05 + 0.3 * z).toFloat()))
        }
        for (i in 0 until 14) {
            val lane = Noise.hash(i, 1, seed) * 2 - 1
            val ph = ((t * (0.25 + Noise.hash(i, 2, seed) * 0.4) + Noise.hash(i, 3, seed)) % 1.0)
            val z = ph * ph
            val y = horizon + (H - horizon) * z.toFloat()
            val x = W / 2 + lane * (60f + 1400f * z.toFloat())
            c.drawLine(x, y, x, y - 30f - 120f * z.toFloat(), Paint(color = Colors.GOLD_LIGHT, strokeWidth = 2f + 4f * z.toFloat(), style = PaintStyle.STROKE, alpha = 0.7f))
        }
        c.drawRect(0f, horizon - 160f, W, horizon + 40f, Paint(shader = Shader.Linear(0f, horizon - 160f, 0f, horizon + 40f, intArrayOf(Colors.TRANSPARENT, Colors.withAlpha(Colors.GOLD, 0.12f), Colors.TRANSPARENT), floatArrayOf(0f, 0.7f, 1f))))
    }

    private fun bokeh(c: Canvas2D, t: Double, seed: Int) {
        c.drawRect(0f, 0f, W, H, Paint(shader = Shader.Linear(0f, 0f, W, H, intArrayOf(0xFF08080B.toInt(), 0xFF17130C.toInt()), floatArrayOf(0f, 1f))))
        for (i in 0 until 40) {
            val x = (Noise.hash(i, 1, seed) * W + t * (10 + 20 * Noise.hash(i, 2, seed))).toFloat() % (W + 200f) - 100f
            val y = Noise.hash(i, 3, seed) * H + (sin(t * 0.3 + i) * 20).toFloat()
            val r = 30f + Noise.hash(i, 4, seed) * 110f
            val col = if (Noise.hash(i, 5, seed) > 0.3f) Colors.GOLD else Colors.IVORY
            val a = 0.06f + 0.14f * Ease.pulse(t + i * 0.7, 0.1).toFloat()
            c.drawCircle(x, y, r, Paint(shader = Shader.Radial(x, y, r, intArrayOf(Colors.withAlpha(col, a * 2), Colors.withAlpha(col, a), Colors.TRANSPARENT), floatArrayOf(0f, 0.8f, 1f))))
        }
    }

    private fun paperStorm(c: Canvas2D, t: Double, seed: Int) {
        studioBackground(c, t, seed)
        for (i in 0 until 26) {
            val depth = 0.4f + Noise.hash(i, 1, seed) * 0.9f
            val x = (Noise.hash(i, 2, seed) * W + t * 40 * depth).toFloat() % (W + 300f) - 150f
            val y = ((Noise.hash(i, 3, seed) * H + t * 70 * depth) % (H + 300) - 150).toFloat()
            c.save(); c.translate(x, y); c.rotate((t * 30 * (Noise.hash(i, 4, seed) - 0.5) + i * 37).toFloat()); c.scale(depth, depth)
            c.drawRect(-90f, -120f, 90f, 120f, Paint(color = Colors.PAPER, alpha = 0.55f + 0.4f * (depth - 0.4f)))
            for (k in 0 until 9) c.drawRect(-70f, -95f + k * 22f, 70f - (k % 3) * 20f, -89f + k * 22f, Paint(color = 0xFF5A5246.toInt(), alpha = 0.5f))
            c.restore()
        }
    }

    private fun boardroom(c: Canvas2D, t: Double, seed: Int) {
        c.drawRect(0f, 0f, W, H, Paint(shader = Shader.Linear(0f, 0f, 0f, H, intArrayOf(0xFF0B0B0E.toInt(), 0xFF17150F.toInt()), floatArrayOf(0f, 1f))))
        // windows with light
        for (i in 0 until 6) {
            val x = 160f + i * 280f
            c.drawRect(x, 90f, x + 220f, 470f, Paint(shader = Shader.Linear(x, 90f, x, 470f, intArrayOf(Colors.withAlpha(Colors.GOLD_LIGHT, 0.20f), Colors.withAlpha(Colors.GOLD, 0.05f)), floatArrayOf(0f, 1f))))
        }
        val vp = W / 2 + (sin(t * 0.25) * 40).toFloat()
        val table = Path().moveTo(vp - 60f, 520f).lineTo(vp + 60f, 520f).lineTo(W * 0.86f, H).lineTo(W * 0.14f, H).close()
        c.drawPath(table, Paint(shader = Shader.Linear(0f, 520f, 0f, H, intArrayOf(0xFF2A2116.toInt(), 0xFF0E0B07.toInt()), floatArrayOf(0f, 1f))))
        c.drawPath(table, Paint(color = Colors.GOLD, style = PaintStyle.STROKE, strokeWidth = 2f, alpha = 0.35f))
        for (k in 0 until 6) {
            val z = k / 6f
            val y = 540f + (H - 540f) * z * z
            val spread = 80f + (W * 0.38f) * z * z
            val sz = 30f + 120f * z * z
            for (side in listOf(-1f, 1f)) {
                val x = vp + side * (spread + sz * 0.6f)
                c.drawRoundRect(x - sz / 2, y - sz * 1.4f, x + sz / 2, y, sz * 0.2f, Paint(color = 0xFF060607.toInt()))
            }
        }
    }
}
