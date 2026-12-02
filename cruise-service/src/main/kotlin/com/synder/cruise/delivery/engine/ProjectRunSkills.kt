package com.synder.cruise.delivery.engine

import com.synder.cruise.delivery.process.OpenedSkills
import com.synder.cruise.delivery.process.ReadOnlyMount
import com.synder.cruise.delivery.process.RunSkillsOpener
import com.synder.cruise.shared.files.AgentFiles
import com.synder.cruise.skills.domain.MappedSkill
import com.synder.cruise.skills.domain.RunSkillFiles
import com.synder.cruise.skills.domain.RunSkills
import com.synder.cruise.skills.service.CollectionFiles
import com.synder.cruise.skills.service.MappedSkills
import com.synder.cruise.skills.service.SkillDirectories
import com.synder.cruise.skills.service.SkillFilesInUse
import com.synder.cruise.skills.service.SkillLibraryLock
import com.synder.cruise.skills.service.SkillLinks
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantSource
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.util.UUID
import mu.KotlinLogging
import org.springframework.stereotype.Component

private val logger = KotlinLogging.logger {}

/**
 * What a run of a project gets of its organization's library of skills, from one reading of its project's mapping — the one
 * its prompt was written with when the launcher hands it on ([RunSkills]), else one made now: the usable skills its
 * phases are given ([MappedSkills]) are what its project's Claude `skills/` links to, by the name a session invokes each
 * by — through each collection's link, so an update of the collection reaches the next run with no change here — beside a
 * link per entry of the server's own `skills/` whose name no such skill has ([SkillLinks]). The collections those lead
 * through, each at the revision its link points at now, are what the run's sandbox shows read-only, at the link's path.
 *
 * The run holds all of it ([SkillFilesInUse]) — the collections, their revisions, its links — from before its links are
 * made until it closes, and its organization's library is swept once it has ([SkillLibraryLock.sweepWhenFree]). None for
 * the root project, whose Claude directory is the server's and links to no organization's skills.
 */
@Component
class ProjectRunSkills(
    private val tenantSource: TenantSource,
    /** The skills a project's phases are given. */
    private val mappedSkills: MappedSkills,
    /** The server's own `skills/`, which a project links to under the names its organization's skills leave free. */
    private val claudeProcessEnvironment: ClaudeProcessEnvironment,
    private val skillFilesInUse: SkillFilesInUse,
    private val skillLibraryLock: SkillLibraryLock,
) : RunSkillsOpener {
    override fun open(
        projectRoot: File,
        given: RunSkills?,
    ): OpenedSkills {
        val tenant =
            tenantSource.current()?.takeUnless { it.isPlatform }?.takeIf { it.projectId != null && it.storageKey.isNotEmpty() }
                ?: return OpenedSkills.NONE
        return try {
            openFor(tenant, projectRoot.absoluteFile, given ?: mappedSkills.forRun(tenant))
        } catch (e: Exception) {
            logger.warn(e) { "The run of ${projectRoot.path} starts without its organization's skills" }
            OpenedSkills.without(NOT_OPENED)
        }
    }

    private fun openFor(
        tenant: Tenant,
        root: File,
        runSkills: RunSkills,
    ): OpenedSkills {
        val library = SkillDirectories.libraryIn(root.parentFile, tenant.orgId).toPath()
        val skills = runSkills.usable()
        val wanted = wanted(library, skills)
        val collections = skills.mapTo(linkedSetOf()) { it.collectionId }
        // Resolved and held in one step against the library's sweep: no revision read here is put aside before it is held.
        val (revisions, held) =
            skillFilesInUse.settled {
                val revisions = collections.mapNotNull { id -> revisionOf(library, id)?.let { id to it } }.toMap()
                revisions to skillFilesInUse.hold(RunSkillFiles(tenant.orgId, root.toPath(), collections, revisions.values.toSet(), wanted.keys))
            }
        val mounts = revisions.map { (id, revision) -> ReadOnlyMount(library.resolve(revision).toFile(), library.resolve(id.toString()).toFile()) }
        val notLinked = if (link(root, tenant.orgId, wanted)) null else NOT_LINKED
        return OpenedSkills(mounts, notLinked) {
            skillFilesInUse.release(held)
            skillLibraryLock.sweepWhenFree(tenant.orgId)
        }
    }

    /** The link of each of [skills] by its name, to its folder through its collection's link in [library], then the server's. */
    private fun wanted(
        library: Path,
        skills: List<MappedSkill>,
    ): Map<String, Path> {
        val wanted = linkedMapOf<String, Path>()
        for (skill in skills) {
            val collection = library.resolve(skill.collectionId.toString())
            wanted.putIfAbsent(skill.name, if (skill.path.isEmpty()) collection else collection.resolve(skill.path))
        }
        val own = wanted.keys.mapTo(mutableSetOf()) { it.lowercase() }
        for (entry in serverSkills()) {
            if (entry.name.lowercase() !in own) wanted.putIfAbsent(entry.name, entry.toPath().toAbsolutePath())
        }
        return wanted
    }

    /** The revision collection [id]'s link in [library] points at, when it is a directory of the portal's own; null otherwise. */
    private fun revisionOf(
        library: Path,
        id: UUID,
    ): String? = CollectionFiles.revisionOf(library, id)?.takeIf { Files.isDirectory(library.resolve(it), LinkOption.NOFOLLOW_LINKS) }

    /**
     * The project's `skills/` made [wanted], a link a live run of it holds kept; whether it was. A failure starts the run with
     * what is there.
     */
    private fun link(
        root: File,
        orgId: UUID,
        wanted: Map<String, Path>,
    ): Boolean =
        try {
            // Never through a link a session left in the project's directory ([AgentFiles]).
            AgentFiles.ensureDir(File(root, ClaudeProcessEnvironment.DIR_NAME), root)
            val staging = SkillDirectories.linkStagingIn(root.parentFile, orgId).toPath()
            SkillLinks.refresh(root.toPath(), wanted, staging, ClaudeProcessEnvironment.DIR_NAME) { skillFilesInUse.links(root.toPath()) }
            true
        } catch (e: Exception) {
            logger.warn(e) { "Could not link the skills of ${root.path}" }
            false
        }

    /** The entries of the server's own `skills/` a project links to, hidden ones aside; none when it has no such folder of its own. */
    private fun serverSkills(): List<File> {
        val skills = claudeProcessEnvironment.sharedDirs().firstOrNull { it.name == SkillLinks.SKILLS_DIR } ?: return emptyList()
        return AgentFiles.list(skills, skills).filter { SkillLinks.isEntryName(it.name) }
    }

    companion object {
        /** What a run's log says when its organization's skills could not be read or held for it. The server's log has the cause. */
        const val NOT_OPENED =
            "this run starts without its organization's skills: they could not be read on the server, whose log says why. " +
                "A skill its prompt names may not be there."

        /** What a run's log says when its project's skills could not be linked for it. The server's log has the cause. */
        const val NOT_LINKED =
            "the project's skills could not be linked for this run, so it finds them as the run before left them: " +
                "the server's log says why. A skill its prompt names may not be there."
    }
}
