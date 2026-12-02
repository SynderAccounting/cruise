package com.synder.cruise.skills.service

import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.shared.files.AgentFiles
import java.io.File
import java.nio.file.Path
import java.util.UUID
import mu.KotlinLogging
import org.springframework.stereotype.Component

private val logger = KotlinLogging.logger {}

/**
 * Where an organization's skills live on disk: a directory of the organization's own beside its projects' directories,
 * `{base}/.projects/.org-{organization id}` — dot-prefixed, so no project's storage key can name it, and under `.projects/`,
 * which the root project's sandbox hides. Inside it:
 * - [library], `.cruise-skills/`, which every session sandbox of the organization's projects shows read-only: per
 *   collection a link `{collection id}` to the directory of its current files, `{collection id}.{revision}`, so an update
 *   swaps the whole collection in one step;
 * - [staging], `.staging/`, where a preview, an install or an update unpacks and reads what it fetched, each in a directory
 *   of its own ([staged]), and where a project's skill links are made before they move into place. Never shown to a session.
 *
 * Never inside a repository or a project's directory: sessions write there.
 */
@Component
class SkillDirectories(
    private val settings: DeliverySettingsResolver,
) {
    /** `{base}/.projects`, where every project but the root project keeps its directory. */
    fun projectsDir(): File = File(File(settings.reposBase(DEFAULT_BASE)).absoluteFile, DeliverySettingsResolver.PROJECTS_DIR)

    fun organization(orgId: UUID): File = organizationIn(projectsDir(), orgId)

    fun library(orgId: UUID): File = libraryIn(projectsDir(), orgId)

    fun staging(orgId: UUID): File = File(organization(orgId), STAGING_DIR)

    /** [library] as a path, made when it is missing: where an install or an update moves a collection's files. */
    fun ensureLibrary(orgId: UUID): Path = AgentFiles.ensureDir(library(orgId), projectsDir()).toPath()

    /** [work] in a staging directory of its own inside [staging], deleted after, whatever became of the work. */
    fun <T> staged(
        orgId: UUID,
        work: (File) -> T,
    ): T {
        val root = projectsDir()
        val stage = AgentFiles.ensureDir(File(staging(orgId), UUID.randomUUID().toString()), root)
        try {
            return work(stage)
        } finally {
            if (!AgentFiles.deleteTree(stage, root)) logger.warn { "Could not delete all of $stage, a staging directory of skills" }
        }
    }

    /** Whether collection [collectionId]'s files are in [orgId]'s library: its link leads to a folder of its own. */
    fun inPlace(
        orgId: UUID,
        collectionId: UUID,
    ): Boolean = CollectionFiles.inPlace(library(orgId).toPath(), collectionId)

    companion object {
        const val ORGANIZATION_PREFIX = ".org-"
        const val LIBRARY_DIR = ".cruise-skills"
        const val STAGING_DIR = ".staging"

        /** Inside [STAGING_DIR]: where a project's skill links are made before they move into its Claude directory. */
        const val LINKS_DIR = "links"
        private const val DEFAULT_BASE = "/opt/repos"

        /** Organization [orgId]'s directory among the projects' directories, [projectsDir]. */
        fun organizationIn(
            projectsDir: File,
            orgId: UUID,
        ): File = File(projectsDir, "$ORGANIZATION_PREFIX$orgId")

        fun libraryIn(
            projectsDir: File,
            orgId: UUID,
        ): File = File(organizationIn(projectsDir, orgId), LIBRARY_DIR)

        fun linkStagingIn(
            projectsDir: File,
            orgId: UUID,
        ): File = File(File(organizationIn(projectsDir, orgId), STAGING_DIR), LINKS_DIR)
    }
}
