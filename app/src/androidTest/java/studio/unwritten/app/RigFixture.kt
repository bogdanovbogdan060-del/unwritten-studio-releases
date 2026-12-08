package studio.unwritten.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * A layered test figure (600×900 canvas) for the cut-out rig: torso, head, two-piece arms, legs, two mouths and two
 * eye states, drawn with Android's own canvas and written as an OpenRaster file the way Krita writes one.
 */
object RigFixture {
    const val W = 600; const val H = 900
    val COAT = Color.rgb(43, 58, 85); val SKIN = Color.rgb(232, 196, 160); val DARK = Color.rgb(26, 26, 26)

    private fun shape(c: Canvas, r: RectF, fill: Int, oval: Boolean = false) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.color = fill; if (oval) c.drawOval(r, p) else c.drawRoundRect(r, 18f, 18f, p)
        p.color = DARK; p.style = Paint.Style.STROKE; p.strokeWidth = 5f
        if (oval) c.drawOval(r, p) else c.drawRoundRect(r, 18f, 18f, p)
    }

    /** (layer name, hidden by default, drawing) bottom to top. */
    val layers: List<Triple<String, Boolean, (Canvas) -> Unit>> = listOf(
        Triple("Leg.R", false) { c -> shape(c, RectF(232f, 600f, 290f, 870f), DARK) },
        Triple("Leg.L", false) { c -> shape(c, RectF(310f, 600f, 368f, 870f), DARK) },
        Triple("Upper arm.L", false) { c -> shape(c, RectF(385f, 330f, 431f, 490f), COAT) },
        Triple("Forearm.L", false) { c -> shape(c, RectF(388f, 480f, 428f, 630f), COAT); shape(c, RectF(386f, 615f, 430f, 659f), SKIN, true) },
        Triple("Torso", false) { c -> shape(c, RectF(215f, 320f, 385f, 620f), COAT); c.drawRect(292f, 330f, 308f, 610f, Paint().apply { color = Color.rgb(212, 175, 55) }) },
        Triple("Head", false) { c -> shape(c, RectF(220f, 120f, 380f, 320f), SKIN, true) },
        Triple("eyes=open", false) { c -> val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = DARK }; c.drawOval(262f, 205f, 280f, 227f, p); c.drawOval(320f, 205f, 338f, 227f, p) },
        Triple("eyes=closed", true) { c -> val p = Paint().apply { color = DARK }; c.drawRect(260f, 214f, 282f, 219f, p); c.drawRect(318f, 214f, 340f, 219f, p) },
        Triple("mouth=neutral", false) { c -> c.drawRect(280f, 265f, 320f, 272f, Paint().apply { color = Color.rgb(122, 42, 42) }) },
        Triple("mouth=open", true) { c -> shape(c, RectF(283f, 255f, 317f, 283f), Color.rgb(90, 26, 26), true) },
        Triple("Upper arm.R", false) { c -> shape(c, RectF(169f, 330f, 215f, 490f), COAT) },
        Triple("Forearm.R", false) { c -> shape(c, RectF(172f, 480f, 212f, 630f), COAT); shape(c, RectF(170f, 615f, 214f, 659f), SKIN, true) },
    )

    private fun png(b: Bitmap) = ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()

    /** The figure as one flat picture on a white backdrop (the "approved drawing"). */
    fun flat(): ByteArray {
        val b = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888); val c = Canvas(b); c.drawColor(Color.WHITE)
        layers.filter { !it.second }.forEach { it.third(c) }
        return png(b)
    }

    fun ora(): ByteArray {
        val bos = ByteArrayOutputStream()
        ZipOutputStream(bos).use { z ->
            val mime = "image/openraster".toByteArray()
            z.putNextEntry(ZipEntry("mimetype").apply { method = ZipEntry.STORED; size = mime.size.toLong(); compressedSize = mime.size.toLong(); crc = java.util.zip.CRC32().apply { update(mime) }.value })
            z.write(mime); z.closeEntry()
            val stack = StringBuilder("<?xml version='1.0' encoding='UTF-8'?>\n<image version=\"0.0.3\" w=\"$W\" h=\"$H\"><stack>")
            layers.withIndex().reversed().forEach { (i, l) -> stack.append("<layer name=\"${l.first}\" src=\"data/layer$i.png\" x=\"0\" y=\"0\" visibility=\"${if (l.second) "hidden" else "visible"}\"/>") }
            stack.append("</stack></image>")
            z.putNextEntry(ZipEntry("stack.xml")); z.write(stack.toString().toByteArray()); z.closeEntry()
            layers.forEachIndexed { i, l ->
                val b = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888); l.third(Canvas(b))
                z.putNextEntry(ZipEntry("data/layer$i.png")); z.write(png(b)); z.closeEntry()
            }
        }
        return bos.toByteArray()
    }
}
