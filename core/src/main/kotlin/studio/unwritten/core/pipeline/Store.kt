package studio.unwritten.core.pipeline

import kotlinx.serialization.KSerializer
import studio.unwritten.core.model.Project
import studio.unwritten.core.util.StudioJson
import java.io.File

/** File-system project store: one directory per project, JSON artifacts written atomically. */
class ProjectStore(val root: File) {
    init { root.mkdirs() }
    fun dir(projectId: String) = File(root, projectId).apply { mkdirs() }
    fun file(projectId: String, name: String) = File(dir(projectId), name).also { it.parentFile.mkdirs() }

    fun <T> save(projectId: String, name: String, ser: KSerializer<T>, value: T) = writeAtomic(file(projectId, name), StudioJson.encodeToString(ser, value))
    fun <T> load(projectId: String, name: String, ser: KSerializer<T>): T? = file(projectId, name).takeIf { it.exists() }?.let { StudioJson.decodeFromString(ser, it.readText()) }
    fun <T> require(projectId: String, name: String, ser: KSerializer<T>): T = load(projectId, name, ser) ?: error("Missing project artifact $name for $projectId")

    fun saveProject(p: Project) = save(p.id, "project.json", Project.serializer(), p)
    fun loadProject(id: String): Project? = load(id, "project.json", Project.serializer())
    fun listProjects(): List<Project> = root.listFiles { f -> f.isDirectory }?.mapNotNull { d -> runCatching { loadProject(d.name) }.getOrNull() }?.sortedByDescending { it.createdAt } ?: emptyList()

    fun writeText(projectId: String, name: String, text: String) = writeAtomic(file(projectId, name), text)

    fun appendLog(projectId: String, line: String) = file(projectId, "production.log").appendText("${java.time.Instant.now()} $line\n")

    /** Deletes a project only on explicit user request; completed projects are never removed automatically. */
    fun deleteProject(projectId: String, confirmedByUser: Boolean) {
        require(confirmedByUser) { "Projects are only deleted after explicit confirmation." }
        File(root, projectId).deleteRecursively()
    }

    private fun writeAtomic(f: File, text: String) {
        val tmp = File(f.parentFile, f.name + ".tmp"); tmp.writeText(text)
        if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
    }
}
