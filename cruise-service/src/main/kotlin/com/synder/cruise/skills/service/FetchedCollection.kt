package com.synder.cruise.skills.service

import java.io.File
import java.nio.file.Path
import java.util.UUID

/**
 * A collection's files fetched into a staging directory and made fit to keep ([CollectionTree]): where they are ([dir]),
 * where they came from — the repository's address, a plugin's marketplace's, or the archive's file name — the commit read,
 * what they hold, how many bytes they take ([bytes]), and for a Claude Code plugin what else of it there is ([plugin]).
 */
data class FetchedCollection(
    val dir: Path,
    val sourceUrl: String?,
    val sourceRef: String?,
    val scan: SkillScan,
    val bytes: Long,
    val plugin: FetchedPlugin? = null,
) {
    /**
     * These files as a session finds them once they are collection [id]'s in the organization's [library]: a plugin's skills
     * name the collection's folder where they name the plugin's ([PluginRootText]); the bytes they take then.
     */
    fun placedIn(
        library: File,
        id: UUID,
    ): FetchedCollection =
        plugin?.let { copy(bytes = bytes + PluginRootText.place(dir, it.skillFolders, File(library, id.toString()).absoluteFile.normalize().path)) }
            ?: this
}
