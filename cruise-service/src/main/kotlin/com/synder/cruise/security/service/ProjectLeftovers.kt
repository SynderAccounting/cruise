package com.synder.cruise.security.service

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.docs.ProjectDocumentsCleanup
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantContext
import com.synder.cruise.tenancy.domain.Project
import java.nio.file.Path
import mu.KotlinLogging
import org.springframework.stereotype.Component

private val logger = KotlinLogging.logger {}

/**
 * Where a project keeps what is not in the database, as a deletion finds it: its directory under the repositories' base
 * ([directoryOf]) and its documents' S3 store ([locateDocuments]), read while its rows — its own settings rows among them —
 * still exist; and, once they are gone, the keys of its documents there ([listDocuments]). Paths, buckets and folders go to the
 * server's log only.
 */
@Component
class ProjectLeftovers(
    private val settings: DeliverySettingsResolver,
    private val documents: ProjectDocumentsCleanup,
) {
    /** A project's document store, or why it could not be read; neither when it has no S3 connection. */
    data class Located(
        val store: ProjectDocumentsCleanup.ProjectDocuments?,
        val problem: String?,
    ) {
        /** Whether the project keeps documents in S3 — also when its connection could not be read. */
        val inS3: Boolean get() = store != null || problem != null
    }

    /**
     * [project]'s directory as the repositories' base gives it to the project — or null unless it sits strictly under
     * `{base}/.projects/` with the storage key as its own name.
     */
    fun directoryOf(project: Project): Path? {
        if (!STORAGE_KEY.matches(project.storageKey)) return null
        val root =
            TenantContext.run(Tenant(project.orgId, project.id, project.storageKey)) {
                settings.getString(DeliverySettingKeys.REPOS_BASE_PATH, DEFAULT_REPOS_BASE)
            }
        return projectDirectory(root, project.storageKey)
    }

    /** The document store of the project [tenant] names, read as that project — its own S3 connection when it has one. */
    fun locateDocuments(tenant: Tenant): Located =
        try {
            Located(documents.locate(tenant), null)
        } catch (e: Exception) {
            logger.warn(e) { "The S3 store of project ${tenant.storageKey} (${tenant.projectId}) could not be read: ${e.message}" }
            Located(null, NOT_LISTED)
        }

    /** The keys of deleted [project]'s documents in [store], listed now — or why they could not be. */
    fun listDocuments(
        project: Project,
        store: ProjectDocumentsCleanup.ProjectDocuments,
    ): Pair<List<String>?, String?> =
        try {
            store.keys() to null
        } catch (e: Exception) {
            logger.warn(e) { "Project ${project.key} (${project.id}) is deleted, but its documents in S3 could not be listed: ${e.message}" }
            null to NOT_LISTED
        }

    companion object {
        /** The repositories' base when no setting names one — what every reader of the setting falls back to. */
        internal const val DEFAULT_REPOS_BASE = "/opt/repos"

        private const val NOT_LISTED = "The documents in S3 could not be listed: see the server's log"

        /** A project's directory name, as the database's `ck_projects_storage_key` has it. */
        private val STORAGE_KEY = Regex("^[a-z0-9][a-z0-9-]{0,62}$")

        /**
         * The directory [resolved] names — the repositories' base as a project reads it — when it is [storageKey]'s own: a
         * directory name of its own, sitting strictly under `{base}/.projects/` once normalized. Null for anything else: an
         * empty or malformed key, a path that leaves `.projects/` or is `.projects/` itself.
         */
        internal fun projectDirectory(
            resolved: String,
            storageKey: String,
        ): Path? {
            if (!STORAGE_KEY.matches(storageKey)) return null
            val directory = Path.of(resolved).toAbsolutePath().normalize()
            val projectsDir = directory.parent ?: return null
            val inside = projectsDir.fileName?.toString() == DeliverySettingsResolver.PROJECTS_DIR && projectsDir.parent != null
            return directory.takeIf { inside && it.fileName.toString() == storageKey && it.startsWith(projectsDir) && it != projectsDir }
        }
    }
}
