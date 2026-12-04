package studio.unwritten.core.channels

import studio.unwritten.core.character.CharacterLibrary
import studio.unwritten.core.pipeline.ProjectStore

/**
 * Channels are independent workspaces inside the app (not YouTube or Google accounts): every project and every
 * character belongs to exactly one channel. This brings data from earlier versions into that model without
 * deleting anything. Safe to run on every start; it only changes data that has no owner yet.
 */
object Workspaces {
    data class Report(val projectsAssigned: Int, val charactersAssigned: Int, val charactersCopied: Int)

    fun separate(channels: ChannelStore, library: CharacterLibrary, projects: ProjectStore): Report {
        val list = channels.list().sortedBy { it.createdAt }
        if (list.isEmpty()) return Report(0, 0, 0)
        val home = channels.active() ?: list.first()

        // 1. Projects made before channels existed belong to the first channel (the migrated "UNWRITTEN" setup).
        //    Projects of a channel the user deleted move to the active channel, so they never become unreachable.
        var projectsAssigned = 0
        val first = list.first()
        val ids = list.map { it.id }.toSet()
        for (p in projects.listProjects()) {
            val target = when (p.settings.channelId) { null -> first; in ids -> continue; else -> home }
            projects.saveProject(p.copy(settings = p.settings.copy(channelId = target.id, channelName = target.name)))
            projectsAssigned++
        }

        // 2. Characters: the first channel using one owns it; every further channel using it gets its own copy,
        //    so changing a character in one channel can never change another channel's videos.
        var assigned = 0; var copied = 0
        for (ch in list) {
            val id = ch.character.libraryId ?: continue
            val c = library.get(id) ?: continue
            when (c.ownerChannelId) {
                null -> { library.setOwner(c.id, ch.id); assigned++ }
                ch.id -> Unit
                else -> {
                    val copy = library.copyForChannel(c.id, ch.id)
                    channels.update(ch.id) { it.copy(character = it.character.copy(libraryId = copy.id)) }
                    copied++
                }
            }
        }
        // 3. Characters no channel uses: they belong to the channel that is active now (where the user last worked).
        for (c in library.list()) if (c.ownerChannelId == null || list.none { it.id == c.ownerChannelId }) { library.setOwner(c.id, home.id); assigned++ }
        return Report(projectsAssigned, assigned, copied)
    }
}
