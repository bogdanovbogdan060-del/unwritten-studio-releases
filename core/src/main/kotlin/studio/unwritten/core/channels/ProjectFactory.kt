package studio.unwritten.core.channels

import studio.unwritten.core.character.CharacterLibrary
import studio.unwritten.core.model.*
import studio.unwritten.core.pipeline.ProjectStore
import studio.unwritten.core.util.StudioJson
import studio.unwritten.core.util.newId
import java.io.File

/**
 * Creates a production from a channel. Everything channel-specific is resolved here, once:
 * voice and speed for the chosen language, writing brief, branding, pacing and the character.
 * The character and logo files are copied into the project, and a full snapshot of the channel is
 * stored beside it, so later edits to (or deletion of) the channel never change this project.
 */
object ProjectFactory {
    fun create(
        projects: ProjectStore, channels: ChannelStore, channelId: String, topic: String, ownerUserId: String,
        language: Language, base: ProductionSettings = ProductionSettings(), now: Long = System.currentTimeMillis(),
        library: CharacterLibrary? = null,
    ): Project {
        val ch = channels.require(channelId)
        if (topic.trim().length < 3) throw ChannelException("Topic is too short")
        val pid = newId("p_")
        val assets = projects.file(pid, "channel_assets/.keep").parentFile
        val c = ch.character
        // The assigned library character's approved version (frozen copy) takes precedence over legacy channel images.
        val libChar = if (c.mode == CharacterMode.REFERENCE_IMAGE && c.libraryId != null)
            (library ?: throw ChannelException("Character library unavailable")).get(c.libraryId) ?: throw ChannelException("The channel's character was deleted; assign another character")
        else null
        // Never use another channel's character, even if an id were mixed up somewhere.
        if (libChar?.ownerChannelId != null && libChar.ownerChannelId != ch.id) throw ChannelException("The assigned character belongs to another channel; choose one of this channel's characters")
        val approved = libChar?.let { it.approved ?: throw ChannelException("The channel's character \"${it.name}\" has no approved version yet; approve a draft in Character Studio") }
        val images = when {
            approved != null -> approved.images.filter { it.view.usedInVideo }.ifEmpty { approved.images }.mapIndexed { i, img ->
                val src = library!!.file(libChar, img.file)
                if (!src.isFile) throw ChannelException("Character image is missing; approve the character again")
                val dst = File(assets, "character_v${approved.version}_$i.png"); src.copyTo(dst, overwrite = true)
                // Views not used for framing are presented as the main view.
                PresenterImage(dst.absolutePath, if (img.view.usedInVideo) img.view else ReferenceView.PRIMARY, img.hasAlpha, img.sha256)
            }
            c.mode == CharacterMode.REFERENCE_IMAGE -> c.references.map { ref ->
                val src = channels.workingFile(ch, ref)
                if (!src.isFile) throw ChannelException("Character image is missing from the channel; re-upload it")
                val dst = File(assets, "character_${ref.id}.png"); src.copyTo(dst, overwrite = true)
                PresenterImage(dst.absolutePath, ref.view, ref.hasAlpha, ref.sha256)
            }
            else -> emptyList()
        }
        if (c.mode == CharacterMode.REFERENCE_IMAGE && images.isEmpty()) throw ChannelException("The channel uses its own character but no image is uploaded")
        // The cut-out rig, only when the user chose to use it in videos; its part files are copied like the images.
        val rig = libChar?.rig?.takeIf { it.useInVideos && approved != null }
        val rigDir = rig?.let { r ->
            File(assets, "rig").also { d ->
                for (part in r.parts) {
                    val src = File(library!!.dir(libChar.id), "rig/${part.file}")
                    if (!src.isFile) throw ChannelException("A part of the character's rig is missing; import the rig again")
                    src.copyTo(File(d, part.file), overwrite = true)
                }
            }.absolutePath
        }
        val logo = ch.logoFile?.takeIf { ch.branding.showLogo }?.let { rel -> channels.resolve(ch, rel) }?.let { src ->
            File(assets, "logo.png").also { src.copyTo(it, overwrite = true) }.absolutePath
        }
        val voice = ch.voice.forLanguage(language)
        val settings = base.copy(
            language = language,
            voiceId = voice.voiceId,
            voiceSpeed = voice.speed,
            targetMinutes = base.targetMinutes,
            characterEnabled = c.mode != CharacterMode.NONE,
            channelId = ch.id,
            channelName = ch.name,
            channelInstructions = ch.writerBrief(),
            researchInstructions = ch.content.researchInstructions,
            characterId = libChar?.id,
            characterVersion = approved?.version,
            presenter = PresenterSettings(c.mode, images, c.builtin.takeIf { c.mode == CharacterMode.BUILTIN }, c.presence.share, rig, rigDir),
            branding = BrandingSettings(ch.watermarkText(), ch.branding.kicker, logo, ch.branding.accentColor, ch.branding.logoPosition,
                ch.branding.subtitleSize, ch.branding.openingTitle, ch.branding.endCard, ch.branding.thumbnailStyle.designId),
            pacing = ch.pacing,
        )
        val p = Project(pid, topic.trim(), ownerUserId, now, settings, ProjectStatus.QUEUED)
        projects.saveProject(p)
        projects.writeText(pid, "channel_snapshot.json", StudioJson.encodeToString(Channel.serializer(), ch))
        return p
    }
}
