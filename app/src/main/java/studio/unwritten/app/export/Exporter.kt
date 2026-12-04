package studio.unwritten.app.export

import android.content.ContentValues
import android.content.Context
import android.os.Environment
import android.provider.MediaStore
import studio.unwritten.core.model.Project
import studio.unwritten.core.pipeline.Exporter
import java.io.File

/** Publishes the finished MP4 to Movies/UNWRITTEN (visible in Gallery) for manual YouTube upload; extras stay in app storage. */
class MediaStoreExporter(private val context: Context) : Exporter {
    override fun export(project: Project, files: List<File>): List<String> {
        val out = ArrayList<String>()
        val safe = (project.title ?: project.topic).replace(Regex("[^\\p{L}\\p{N} _-]"), "").take(60).trim().ifBlank { project.id }
        for (f in files) {
            if (f.extension.lowercase() != "mp4") { out += f.absolutePath; continue }
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, "$safe.mp4")
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/UNWRITTEN")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values) ?: continue
            try {
                val os = resolver.openOutputStream(uri) ?: throw java.io.IOException("Cannot write to the gallery")
                os.use { o -> f.inputStream().use { it.copyTo(o) } }
                values.clear(); values.put(MediaStore.Video.Media.IS_PENDING, 0); resolver.update(uri, values, null, null)
            } catch (e: Exception) {
                // never leave a hidden, half-written gallery entry behind; the stage reports the error and can be retried
                runCatching { resolver.delete(uri, null, null) }
                throw e
            }
            out += uri.toString()
            out += f.absolutePath
        }
        return out
    }
}
