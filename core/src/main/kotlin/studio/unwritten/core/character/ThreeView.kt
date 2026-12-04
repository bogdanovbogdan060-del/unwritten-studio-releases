package studio.unwritten.core.character

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*

/** Which side of the character a reference picture shows, for 3D reconstruction. */
@Serializable
enum class TurnaroundView { FRONT, SIDE, BACK, UNUSED }

/** Statistics and honest notes about one reconstruction. */
@Serializable
data class ReconstructionReport(
    /** "silhouette_hull" (front + side carved) or "front_inflation" (front only, depth estimated). */
    val method: String,
    val views: List<TurnaroundView>,
    val vertices: Int,
    val triangles: Int,
    val gridCells: Int,
    val heightPx: Map<String, Int>,
    /** Stable codes: no_side_view, no_back_view, thin_side. */
    val warnings: List<String>,
    val millis: Long,
)

class ReconstructionResult(val glb: ByteArray, val report: ReconstructionReport)

/**
 * Splits a character turnaround sheet (several views side by side on one backdrop) into one picture per
 * view. The backdrop is removed by border flood fill; small blobs (labels, captions) are ignored; the
 * remaining figures are separated where whole columns are empty.
 */
object SheetSplitter {
    fun split(sheet: Pixels, tolerance: Int = 36): List<Pixels> {
        val cut = Cutout.removeBackground(sheet, tolerance)
        val w = cut.width; val h = cut.height
        val fg = BooleanArray(w * h) { (cut.argb[it] ushr 24) > 128 }
        // connected components (4-neighbour) with bounding boxes
        val label = IntArray(w * h) { -1 }
        data class Comp(var minX: Int, var minY: Int, var maxX: Int, var maxY: Int, var area: Int)
        val comps = ArrayList<Comp>()
        val stack = IntArray(w * h)
        for (start in 0 until w * h) {
            if (!fg[start] || label[start] >= 0) continue
            val c = Comp(w, h, -1, -1, 0); val id = comps.size; comps += c
            var sp = 0; stack[sp++] = start; label[start] = id
            while (sp > 0) {
                val i = stack[--sp]; val x = i % w; val y = i / w
                c.area++; c.minX = min(c.minX, x); c.maxX = max(c.maxX, x); c.minY = min(c.minY, y); c.maxY = max(c.maxY, y)
                fun push(j: Int) { if (fg[j] && label[j] < 0) { label[j] = id; stack[sp++] = j } }
                if (x > 0) push(i - 1); if (x < w - 1) push(i + 1); if (y > 0) push(i - w); if (y < h - 1) push(i + w)
            }
        }
        if (comps.isEmpty()) return emptyList()
        val tallest = comps.maxOf { it.maxY - it.minY + 1 }
        val keep = comps.indices.filter { val c = comps[it]; (c.maxY - c.minY + 1) >= tallest * 0.25 && c.area >= 64 }.toSet()
        // column occupancy from kept components only
        val col = IntArray(w)
        for (i in 0 until w * h) if (label[i] in keep) col[i % w]++
        val segments = ArrayList<IntRange>()
        var x = 0
        val gap = max(2, w / 200)
        while (x < w) {
            if (col[x] == 0) { x++; continue }
            var end = x
            var y = x
            while (y < w) { if (col[y] > 0) { end = y; y++ } else if (y - end <= gap) y++ else break }
            segments += x..end; x = end + 1
        }
        val crops = segments.mapNotNull { seg ->
            val inSeg = keep.filter { comps[it].minX >= seg.first && comps[it].maxX <= seg.last }
            if (inSeg.isEmpty()) return@mapNotNull null
            val t = inSeg.minOf { comps[it].minY }; val b = inSeg.maxOf { comps[it].maxY }
            val pad = max(2, (b - t) / 40)
            val l = max(0, seg.first - pad); val r = min(w - 1, seg.last + pad); val tt = max(0, t - pad); val bb = min(h - 1, b + pad)
            val nw = r - l + 1; val nh = bb - tt + 1
            val out = IntArray(nw * nh)
            for (yy in 0 until nh) for (xx in 0 until nw) {
                val i = (tt + yy) * w + l + xx
                out[yy * nw + xx] = if (label[i] in keep) cut.argb[i] else 0
            }
            Pixels(nw, nh, out)
        }
        val tallestCrop = crops.maxOfOrNull { it.height } ?: return emptyList()
        return crops.filter { it.height >= tallestCrop * 0.5 && it.width >= 8 }
    }

    /** Default roles for split views in left-to-right order; the user can change every one. */
    fun defaultViews(count: Int): List<TurnaroundView> = when (count) {
        0 -> emptyList()
        1 -> listOf(TurnaroundView.FRONT)
        2 -> listOf(TurnaroundView.FRONT, TurnaroundView.SIDE)
        3 -> listOf(TurnaroundView.FRONT, TurnaroundView.SIDE, TurnaroundView.BACK)
        else -> listOf(TurnaroundView.FRONT) + List(count - 3) { TurnaroundView.UNUSED } + listOf(TurnaroundView.SIDE, TurnaroundView.BACK)
    }
}

/**
 * Builds a textured 3D mesh of a character from orthographic reference views, entirely on the device.
 *
 * This is geometric reconstruction, not a neural network: the front and side silhouettes carve a voxel
 * volume (the visual hull); a smooth surface is extracted with Surface Nets; the user's own front, side and
 * back pixels are projected onto it unchanged, so face, clothing and colours are exactly those of the
 * references. Concavities that no silhouette shows are not reconstructed and nothing is invented.
 */
object ThreeViewModeler {

    private class View(val px: Pixels, val mask: BooleanArray, val left: Int, val top: Int, val right: Int, val bottom: Int) {
        val bw get() = right - left + 1
        val bh get() = bottom - top + 1
        fun inside(x: Double, y: Double): Boolean {
            val xi = floor(x).toInt(); val yi = floor(y).toInt()
            if (xi < 0 || yi < 0 || xi >= px.width || yi >= px.height) return false
            return mask[yi * px.width + xi]
        }
    }

    const val MAX_TEXTURE = 1024

    private fun prepare(src: Pixels, tolerance: Int): View {
        val cut = Cutout.removeBackground(src, tolerance)
        var p = cut
        val longSide = max(p.width, p.height)
        if (longSide > MAX_TEXTURE) p = scale(p, MAX_TEXTURE.toDouble() / longSide)
        val mask = BooleanArray(p.width * p.height) { (p.argb[it] ushr 24) > 128 }
        // drop captions and stray specks; keep every part of the figure of meaningful size (detached hair, props)
        keepSignificant(mask, p.width, p.height)
        var l = p.width; var t = p.height; var r = -1; var b = -1
        for (y in 0 until p.height) for (x in 0 until p.width) if (mask[y * p.width + x]) { l = min(l, x); r = max(r, x); t = min(t, y); b = max(b, y) }
        if (r < 0 || b - t < 16) throw ModelException("A reference view shows no character after removing the background", "view_empty")
        return View(bleed(p, mask), mask, l, t, r, b)
    }

    private fun keepSignificant(mask: BooleanArray, w: Int, h: Int) {
        val label = IntArray(w * h) { -1 }; val stack = IntArray(w * h); var bestArea = 0; var n = 0
        val areas = ArrayList<Int>()
        for (s in mask.indices) {
            if (!mask[s] || label[s] >= 0) continue
            var sp = 0; stack[sp++] = s; label[s] = n; var area = 0
            while (sp > 0) {
                val i = stack[--sp]; area++; val x = i % w; val y = i / w
                fun push(j: Int) { if (mask[j] && label[j] < 0) { label[j] = n; stack[sp++] = j } }
                if (x > 0) push(i - 1); if (x < w - 1) push(i + 1); if (y > 0) push(i - w); if (y < h - 1) push(i + w)
            }
            areas += area; bestArea = max(bestArea, area)
            n++
        }
        for (i in mask.indices) if (mask[i] && areas[label[i]] < bestArea * 0.03) mask[i] = false
    }

    /** Box-filtered downscale. */
    private fun scale(p: Pixels, k: Double): Pixels {
        val nw = max(1, (p.width * k).roundToInt()); val nh = max(1, (p.height * k).roundToInt())
        val out = IntArray(nw * nh)
        for (y in 0 until nh) for (x in 0 until nw) {
            val x0 = (x / k).toInt(); val x1 = min(p.width, max(x0 + 1, ((x + 1) / k).toInt()))
            val y0 = (y / k).toInt(); val y1 = min(p.height, max(y0 + 1, ((y + 1) / k).toInt()))
            var a = 0L; var r = 0L; var g = 0L; var bl = 0L; var cnt = 0
            for (yy in y0 until y1) for (xx in x0 until x1) { val c = p.argb[yy * p.width + xx]; val al = c ushr 24; a += al; r += (c shr 16 and 255) * al; g += (c shr 8 and 255) * al; bl += (c and 255) * al; cnt++ }
            out[y * nw + x] = if (a == 0L) 0 else (((a / cnt).toInt() shl 24) or ((r / a).toInt() shl 16) or ((g / a).toInt() shl 8) or (bl / a).toInt())
        }
        return Pixels(nw, nh, out)
    }

    /** Fills transparent pixels with the nearest figure colour so texture filtering never pulls in the backdrop. */
    private fun bleed(p: Pixels, mask: BooleanArray): Pixels {
        val w = p.width; val h = p.height
        val out = IntArray(w * h); val done = BooleanArray(w * h)
        val q = IntArray(w * h); var qh = 0; var qt = 0
        for (i in 0 until w * h) if (mask[i]) { out[i] = p.argb[i] or (0xFF shl 24); done[i] = true; q[qt++] = i }
        while (qh < qt) {
            val i = q[qh++]; val x = i % w; val y = i / w
            fun spread(j: Int) { if (!done[j]) { done[j] = true; out[j] = out[i]; q[qt++] = j } }
            if (x > 0) spread(i - 1); if (x < w - 1) spread(i + 1); if (y > 0) spread(i - w); if (y < h - 1) spread(i + w)
        }
        return Pixels(w, h, out)
    }

    /**
     * @param views the user's pictures per role; FRONT is required.
     * @param sideFacesRight true when the side picture shows the character looking towards the image's right edge.
     * @param encodePng platform PNG encoder for the textures.
     */
    fun build(views: Map<TurnaroundView, Pixels>, sideFacesRight: Boolean = true, resolution: Int = 160, tolerance: Int = 36, encodePng: (Pixels) -> ByteArray): ReconstructionResult {
        val t0 = System.currentTimeMillis()
        val frontSrc = views[TurnaroundView.FRONT] ?: throw ModelException("A front view is required", "no_front_view")
        val front = prepare(frontSrc, tolerance)
        val side = views[TurnaroundView.SIDE]?.let { prepare(it, tolerance) }
        val back = views[TurnaroundView.BACK]?.let { prepare(it, tolerance) }
        val warnings = ArrayList<String>()
        if (side == null) warnings += "no_side_view"
        if (back == null) warnings += "no_back_view"
        val ny = resolution
        val pad = 2
        val sf = ny.toDouble() / front.bh
        val coreX = front.bw * sf
        val nx = ceil(coreX).toInt() + 2 * pad + 1
        val NY = ny + 2 * pad + 1
        if (side != null && side.bw * (ny.toDouble() / side.bh) < 3) warnings += "thin_side"

        // ---------- occupancy
        val nz: Int; val coreZ: Double
        val inflate: FloatArray?
        if (side != null) {
            val ss = ny.toDouble() / side.bh
            coreZ = side.bw * ss; nz = ceil(coreZ).toInt() + 2 * pad + 1; inflate = null
        } else {
            // distance (in cells) from the front silhouette edge, used as half-thickness
            val m = BooleanArray(nx * NY)
            for (j in 0 until NY) for (i in 0 until nx) m[j * nx + i] = frontInside(front, sf, i.toDouble(), j.toDouble(), pad, ny)
            val d = chamfer(m, nx, NY)
            inflate = FloatArray(nx * NY) { (d[it] * 0.85f) }
            val maxH = inflate.maxOrNull() ?: 1f
            coreZ = 2.0 * maxH; nz = ceil(coreZ).toInt() + 2 * pad + 1
        }
        val grid = FloatArray(nx * NY * nz)
        fun idx(i: Int, j: Int, k: Int) = (k * NY + j) * nx + i
        val ss = side?.let { ny.toDouble() / it.bh } ?: 0.0
        val sideRow = BooleanArray(nz)
        for (j in 0 until NY) {
            for (k in 0 until nz) sideRow[k] = side == null || sideInside(side, ss, k.toDouble(), j.toDouble(), pad, ny, sideFacesRight)
            for (i in 0 until nx) {
                if (!frontInside(front, sf, i.toDouble(), j.toDouble(), pad, ny)) continue
                if (inflate != null) {
                    val hh = inflate[j * nx + i]; val cz = pad + coreZ / 2
                    for (k in 0 until nz) if (abs(k - cz) <= hh) grid[idx(i, j, k)] = 1f
                } else for (k in 0 until nz) if (sideRow[k]) grid[idx(i, j, k)] = 1f
            }
        }
        blur(grid, nx, NY, nz); blur(grid, nx, NY, nz)

        // ---------- surface nets
        val mesh = surfaceNets(grid, nx, NY, nz, 0.5f)
        if (mesh.tris.isEmpty()) throw ModelException("The views did not produce a solid shape; check that front and side views are assigned correctly", "empty_mesh")

        // ---------- world coordinates (1 unit = character height, feet at y = 0, centred)
        val cx = pad + coreX / 2; val cz = pad + coreZ / 2
        val nV = mesh.pos.size / 3
        val world = FloatArray(nV * 3)
        for (v in 0 until nV) {
            world[v * 3] = ((mesh.pos[v * 3] - cx) / ny).toFloat()
            world[v * 3 + 1] = ((mesh.pos[v * 3 + 1] - pad) / ny).toFloat()
            world[v * 3 + 2] = ((mesh.pos[v * 3 + 2] - cz) / ny).toFloat()
        }
        // outward vertex normals from the field gradient
        val normals = FloatArray(nV * 3)
        for (v in 0 until nV) {
            val x = mesh.pos[v * 3]; val y = mesh.pos[v * 3 + 1]; val z = mesh.pos[v * 3 + 2]
            fun s(a: Double, b: Double, c: Double) = sample(grid, nx, NY, nz, a, b, c)
            var gx = s(x + 1, y, z) - s(x - 1, y, z); var gy = s(x, y + 1, z) - s(x, y - 1, z); var gz = s(x, y, z + 1) - s(x, y, z - 1)
            val l = sqrt(gx * gx + gy * gy + gz * gz).takeIf { it > 1e-9 } ?: 1.0
            gx = -gx / l; gy = -gy / l; gz = -gz / l
            normals[v * 3] = gx.toFloat(); normals[v * 3 + 1] = gy.toFloat(); normals[v * 3 + 2] = gz.toFloat()
        }

        // ---------- texture projection: each triangle takes the view that faces it most directly
        val groups = HashMap<TurnaroundView, MutableList<Int>>()
        for (t in 0 until mesh.tris.size / 3) {
            var nxs = 0.0; var nzs = 0.0
            for (c in 0 until 3) { val v = mesh.tris[t * 3 + c]; nxs += normals[v * 3]; nzs += normals[v * 3 + 2] }
            val ang = Math.toDegrees(atan2(nxs, nzs))
            val role = when {
                side == null -> if (nzs >= 0) TurnaroundView.FRONT else TurnaroundView.BACK
                abs(ang) <= 50 -> TurnaroundView.FRONT
                abs(ang) >= 130 -> TurnaroundView.BACK
                else -> TurnaroundView.SIDE
            }
            groups.getOrPut(role) { ArrayList() } += t
        }
        val fill = averageColor(front)
        fun uv(role: TurnaroundView, v: Int): Pair<Float, Float>? {
            val x = mesh.pos[v * 3]; val y = mesh.pos[v * 3 + 1]; val z = mesh.pos[v * 3 + 2]
            return when (role) {
                TurnaroundView.FRONT -> { val px = front.left + (x - pad) / sf; val py = front.top + (ny - (y - pad)) / sf; (px / front.px.width).toFloat() to (py / front.px.height).toFloat() }
                TurnaroundView.BACK -> back?.let { b ->
                    val sb = ny.toDouble() / b.bh
                    val fx = ((x - pad) / coreX).coerceIn(0.0, 1.0)
                    val px = b.right + 1 - fx * b.bw; val py = b.top + (ny - (y - pad)) / sb
                    (px / b.px.width).toFloat() to (py / b.px.height).toFloat()
                }
                TurnaroundView.SIDE -> side!!.let { s ->
                    val d = (z - pad) / ss
                    val px = if (sideFacesRight) s.left + d else s.right + 1 - d
                    val py = s.top + (ny - (y - pad)) / ss
                    (px / s.px.width).toFloat() to (py / s.px.height).toFloat()
                }
                TurnaroundView.UNUSED -> null
            }
        }
        val prims = ArrayList<GlbWriter.Primitive>()
        for (role in listOf(TurnaroundView.FRONT, TurnaroundView.SIDE, TurnaroundView.BACK)) {
            val ts = groups[role] ?: continue
            val remap = HashMap<Int, Int>(); val pos = ArrayList<Float>(); val nor = ArrayList<Float>(); val tex = ArrayList<Float>(); val ind = IntArray(ts.size * 3)
            val textured = role != TurnaroundView.BACK || back != null
            for ((n, t) in ts.withIndex()) for (c in 0 until 3) {
                val v = mesh.tris[t * 3 + c]
                ind[n * 3 + c] = remap.getOrPut(v) {
                    pos += world[v * 3]; pos += world[v * 3 + 1]; pos += world[v * 3 + 2]
                    nor += normals[v * 3]; nor += normals[v * 3 + 1]; nor += normals[v * 3 + 2]
                    if (textured) { val (u, w) = uv(role, v)!!; tex += u; tex += w }
                    remap.size
                }
            }
            val image = if (!textured) null else when (role) { TurnaroundView.FRONT -> front.px; TurnaroundView.SIDE -> side!!.px; else -> back!!.px }
            prims += GlbWriter.Primitive(role.name.lowercase(), pos.toFloatArray(), nor.toFloatArray(), if (textured) tex.toFloatArray() else null, ind, image?.let(encodePng), if (textured) null else fill)
        }
        val glb = GlbWriter.write(prims, "UNWRITTEN STUDIO three-view reconstruction")
        val report = ReconstructionReport(
            method = if (side != null) "silhouette_hull" else "front_inflation",
            views = listOfNotNull(TurnaroundView.FRONT, side?.let { TurnaroundView.SIDE }, back?.let { TurnaroundView.BACK }),
            vertices = nV, triangles = mesh.tris.size / 3, gridCells = nx * NY * nz,
            heightPx = listOfNotNull("front" to front.bh, side?.let { "side" to it.bh }, back?.let { "back" to it.bh }).toMap(),
            warnings = warnings, millis = System.currentTimeMillis() - t0,
        )
        return ReconstructionResult(glb, report)
    }

    private fun frontInside(f: View, sf: Double, i: Double, j: Double, pad: Int, ny: Int): Boolean {
        val px = f.left + (i - pad) / sf; val py = f.top + (ny - (j - pad)) / sf
        return f.inside(px, py)
    }

    private fun sideInside(s: View, ss: Double, k: Double, j: Double, pad: Int, ny: Int, facesRight: Boolean): Boolean {
        val d = (k - pad) / ss
        val px = if (facesRight) s.left + d else s.right + 1 - d
        val py = s.top + (ny - (j - pad)) / ss
        return s.inside(px, py)
    }

    private fun averageColor(v: View): FloatArray {
        var r = 0.0; var g = 0.0; var b = 0.0; var n = 0
        for (i in v.mask.indices) if (v.mask[i]) { val c = v.px.argb[i]; r += c shr 16 and 255; g += c shr 8 and 255; b += c and 255; n++ }
        fun lin(x: Double) = (x / max(1, n) / 255.0).let { if (it <= 0.04045) it / 12.92 else ((it + 0.055) / 1.055).pow(2.4) }.toFloat()
        return floatArrayOf(lin(r), lin(g), lin(b), 1f)
    }

    /** Two-pass chamfer distance (3-4 metric) from the outside of [m], in cells. */
    private fun chamfer(m: BooleanArray, w: Int, h: Int): FloatArray {
        val big = 1e9f
        val d = FloatArray(w * h) { if (m[it]) big else 0f }
        for (y in 0 until h) for (x in 0 until w) {
            val i = y * w + x; if (d[i] == 0f) continue
            var v = d[i]
            if (x > 0) v = min(v, d[i - 1] + 1f); if (y > 0) v = min(v, d[i - w] + 1f)
            if (x > 0 && y > 0) v = min(v, d[i - w - 1] + 1.4142f); if (x < w - 1 && y > 0) v = min(v, d[i - w + 1] + 1.4142f)
            if (x == 0 || y == 0 || x == w - 1 || y == h - 1) v = min(v, 1f)
            d[i] = v
        }
        for (y in h - 1 downTo 0) for (x in w - 1 downTo 0) {
            val i = y * w + x; if (d[i] == 0f) continue
            var v = d[i]
            if (x < w - 1) v = min(v, d[i + 1] + 1f); if (y < h - 1) v = min(v, d[i + w] + 1f)
            if (x < w - 1 && y < h - 1) v = min(v, d[i + w + 1] + 1.4142f); if (x > 0 && y < h - 1) v = min(v, d[i + w - 1] + 1.4142f)
            d[i] = v
        }
        return d
    }

    /** Separable 3-tap box blur, in place. */
    private fun blur(g: FloatArray, nx: Int, ny: Int, nz: Int) {
        val tmp = FloatArray(g.size)
        fun pass(stride: Int, n: Int, coord: (Int) -> Int) {
            for (i in g.indices) {
                val c = coord(i)
                val a = if (c > 0) g[i - stride] else 0f
                val b = if (c < n - 1) g[i + stride] else 0f
                tmp[i] = (a + g[i] + b) / 3f
            }
            System.arraycopy(tmp, 0, g, 0, g.size)
        }
        pass(1, nx) { it % nx }
        pass(nx, ny) { (it / nx) % ny }
        pass(nx * ny, nz) { it / (nx * ny) }
    }

    private fun sample(g: FloatArray, nx: Int, ny: Int, nz: Int, x: Double, y: Double, z: Double): Double {
        val i = x.coerceIn(0.0, nx - 1.001); val j = y.coerceIn(0.0, ny - 1.001); val k = z.coerceIn(0.0, nz - 1.001)
        val i0 = i.toInt(); val j0 = j.toInt(); val k0 = k.toInt(); val fx = i - i0; val fy = j - j0; val fz = k - k0
        fun v(a: Int, b: Int, c: Int) = g[(c * ny + b) * nx + a].toDouble()
        val c00 = v(i0, j0, k0) * (1 - fx) + v(i0 + 1, j0, k0) * fx
        val c10 = v(i0, j0 + 1, k0) * (1 - fx) + v(i0 + 1, j0 + 1, k0) * fx
        val c01 = v(i0, j0, k0 + 1) * (1 - fx) + v(i0 + 1, j0, k0 + 1) * fx
        val c11 = v(i0, j0 + 1, k0 + 1) * (1 - fx) + v(i0 + 1, j0 + 1, k0 + 1) * fx
        return (c00 * (1 - fy) + c10 * fy) * (1 - fz) + (c01 * (1 - fy) + c11 * fy) * fz
    }

    class Mesh(val pos: DoubleArray, val tris: IntArray)

    /** Naive Surface Nets: one vertex per boundary cell at the mean of its edge crossings, quads across sign changes. */
    fun surfaceNets(g: FloatArray, nx: Int, ny: Int, nz: Int, iso: Float): Mesh {
        fun at(i: Int, j: Int, k: Int) = g[(k * ny + j) * nx + i]
        val cell = IntArray((nx - 1) * (ny - 1) * (nz - 1)) { -1 }
        fun cidx(i: Int, j: Int, k: Int) = (k * (ny - 1) + j) * (nx - 1) + i
        val pos = ArrayList<Double>()
        val corner = arrayOf(intArrayOf(0, 0, 0), intArrayOf(1, 0, 0), intArrayOf(0, 1, 0), intArrayOf(1, 1, 0), intArrayOf(0, 0, 1), intArrayOf(1, 0, 1), intArrayOf(0, 1, 1), intArrayOf(1, 1, 1))
        val edges = arrayOf(0 to 1, 2 to 3, 4 to 5, 6 to 7, 0 to 2, 1 to 3, 4 to 6, 5 to 7, 0 to 4, 1 to 5, 2 to 6, 3 to 7)
        val vals = FloatArray(8)
        var count = 0
        for (k in 0 until nz - 1) for (j in 0 until ny - 1) for (i in 0 until nx - 1) {
            var mask = 0
            for (c in 0 until 8) { vals[c] = at(i + corner[c][0], j + corner[c][1], k + corner[c][2]); if (vals[c] > iso) mask = mask or (1 shl c) }
            if (mask == 0 || mask == 255) continue
            var sx = 0.0; var sy = 0.0; var sz = 0.0; var n = 0
            for ((a, b) in edges) {
                val ia = vals[a] > iso; val ib = vals[b] > iso
                if (ia == ib) continue
                val t = ((iso - vals[a]) / (vals[b] - vals[a])).toDouble()
                sx += corner[a][0] + t * (corner[b][0] - corner[a][0]); sy += corner[a][1] + t * (corner[b][1] - corner[a][1]); sz += corner[a][2] + t * (corner[b][2] - corner[a][2]); n++
            }
            pos += i + sx / n; pos += j + sy / n; pos += k + sz / n
            cell[cidx(i, j, k)] = count++
        }
        val tris = ArrayList<Int>()
        fun quad(a: Int, b: Int, c: Int, d: Int, flip: Boolean) {
            if (a < 0 || b < 0 || c < 0 || d < 0) return
            if (!flip) { tris += a; tris += b; tris += c; tris += a; tris += c; tris += d } else { tris += a; tris += c; tris += b; tris += a; tris += d; tris += c }
        }
        for (k in 1 until nz - 1) for (j in 1 until ny - 1) for (i in 1 until nx - 1) {
            val inside = at(i, j, k) > iso
            // edge along +x
            if (i < nx - 1 && (at(i + 1, j, k) > iso) != inside)
                quad(cell[cidx(i, j - 1, k - 1)], cell[cidx(i, j, k - 1)], cell[cidx(i, j, k)], cell[cidx(i, j - 1, k)], !inside)
            if (j < ny - 1 && (at(i, j + 1, k) > iso) != inside)
                quad(cell[cidx(i - 1, j, k - 1)], cell[cidx(i - 1, j, k)], cell[cidx(i, j, k)], cell[cidx(i, j, k - 1)], !inside)
            if (k < nz - 1 && (at(i, j, k + 1) > iso) != inside)
                quad(cell[cidx(i - 1, j - 1, k)], cell[cidx(i, j - 1, k)], cell[cidx(i, j, k)], cell[cidx(i - 1, j, k)], !inside)
        }
        return Mesh(pos.toDoubleArray(), tris.toIntArray())
    }
}

/** Minimal glTF 2.0 binary writer: unlit, one material per primitive, embedded PNG textures. */
object GlbWriter {
    class Primitive(val name: String, val positions: FloatArray, val normals: FloatArray, val uvs: FloatArray?, val indices: IntArray, val png: ByteArray?, val color: FloatArray?)

    fun write(prims: List<Primitive>, generator: String): ByteArray {
        val bin = ByteArrayOutputStream()
        val views = ArrayList<JsonObject>(); val accessors = ArrayList<JsonObject>()
        val images = ArrayList<JsonObject>(); val textures = ArrayList<JsonObject>(); val materials = ArrayList<JsonObject>(); val primitives = ArrayList<JsonObject>()
        fun align() { while (bin.size() % 4 != 0) bin.write(0) }
        fun view(bytes: ByteArray, target: Int?): Int {
            align(); val off = bin.size(); bin.write(bytes)
            views += buildJsonObject { put("buffer", 0); put("byteOffset", off); put("byteLength", bytes.size); target?.let { put("target", it) } }
            return views.size - 1
        }
        fun floats(a: FloatArray) = ByteBuffer.allocate(a.size * 4).order(ByteOrder.LITTLE_ENDIAN).apply { asFloatBuffer().put(a) }.array()
        fun ints(a: IntArray) = ByteBuffer.allocate(a.size * 4).order(ByteOrder.LITTLE_ENDIAN).apply { asIntBuffer().put(a) }.array()
        for (p in prims) {
            if (p.indices.isEmpty()) continue
            val n = p.positions.size / 3
            val mn = FloatArray(3) { Float.MAX_VALUE }; val mx = FloatArray(3) { -Float.MAX_VALUE }
            for (v in 0 until n) for (c in 0 until 3) { mn[c] = min(mn[c], p.positions[v * 3 + c]); mx[c] = max(mx[c], p.positions[v * 3 + c]) }
            val posA = accessors.size
            accessors += buildJsonObject { put("bufferView", view(floats(p.positions), 34962)); put("componentType", 5126); put("count", n); put("type", "VEC3")
                putJsonArray("min") { mn.forEach { add(it) } }; putJsonArray("max") { mx.forEach { add(it) } } }
            val norA = accessors.size
            accessors += buildJsonObject { put("bufferView", view(floats(p.normals), 34962)); put("componentType", 5126); put("count", n); put("type", "VEC3") }
            val uvA = p.uvs?.let { uvs -> accessors.size.also { accessors += buildJsonObject { put("bufferView", view(floats(uvs), 34962)); put("componentType", 5126); put("count", n); put("type", "VEC2") } } }
            val idxA = accessors.size
            accessors += buildJsonObject { put("bufferView", view(ints(p.indices), 34963)); put("componentType", 5125); put("count", p.indices.size); put("type", "SCALAR") }
            val tex = p.png?.let { png ->
                images += buildJsonObject { put("bufferView", view(png, null)); put("mimeType", "image/png"); put("name", p.name) }
                textures += buildJsonObject { put("source", images.size - 1); put("sampler", 0) }
                textures.size - 1
            }
            materials += buildJsonObject {
                put("name", p.name)
                putJsonObject("pbrMetallicRoughness") {
                    if (tex != null) putJsonObject("baseColorTexture") { put("index", tex) }
                    else putJsonArray("baseColorFactor") { (p.color ?: floatArrayOf(0.6f, 0.6f, 0.6f, 1f)).forEach { add(it) } }
                    put("metallicFactor", 0); put("roughnessFactor", 1)
                }
                putJsonObject("extensions") { putJsonObject("KHR_materials_unlit") {} }
            }
            primitives += buildJsonObject {
                putJsonObject("attributes") { put("POSITION", posA); put("NORMAL", norA); uvA?.let { put("TEXCOORD_0", it) } }
                put("indices", idxA); put("material", materials.size - 1); put("mode", 4)
            }
        }
        align()
        val binBytes = bin.toByteArray()
        val json = buildJsonObject {
            putJsonObject("asset") { put("version", "2.0"); put("generator", generator) }
            putJsonArray("extensionsUsed") { add("KHR_materials_unlit") }
            put("scene", 0)
            putJsonArray("scenes") { addJsonObject { putJsonArray("nodes") { add(0) } } }
            putJsonArray("nodes") { addJsonObject { put("name", "character"); put("mesh", 0) } }
            putJsonArray("meshes") { addJsonObject { put("name", "character"); put("primitives", JsonArray(primitives)) } }
            put("materials", JsonArray(materials))
            if (textures.isNotEmpty()) { put("textures", JsonArray(textures)); put("images", JsonArray(images))
                putJsonArray("samplers") { addJsonObject { put("magFilter", 9729); put("minFilter", 9987); put("wrapS", 33071); put("wrapT", 33071) } } }
            put("accessors", JsonArray(accessors)); put("bufferViews", JsonArray(views))
            putJsonArray("buffers") { addJsonObject { put("byteLength", binBytes.size) } }
        }.toString().toByteArray(Charsets.UTF_8)
        val jsonPadded = json + ByteArray((4 - json.size % 4) % 4) { 0x20 }
        val total = 12 + 8 + jsonPadded.size + 8 + binBytes.size
        val out = ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN)
        out.putInt(0x46546C67).putInt(2).putInt(total)
        out.putInt(jsonPadded.size).putInt(0x4E4F534A).put(jsonPadded)
        out.putInt(binBytes.size).putInt(0x004E4942).put(binBytes)
        return out.array()
    }
}
