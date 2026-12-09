package com.synder.cruise.security.service

import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.audit.AuditNote
import com.synder.cruise.audit.domain.AuditLog
import com.synder.cruise.audit.domain.AuditOutcome
import com.synder.cruise.audit.repository.AuditLogRepository
import com.synder.cruise.security.dto.ProjectDirectoryOutcome
import com.synder.cruise.skills.service.SkillDirectories
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.util.UUID
import mu.KotlinLogging
import org.springframework.stereotype.Component

private val logger = KotlinLogging.logger {}

/**
 * What a deleted organization leaves on disk besides its projects' directories: its own, `{base}/.projects/.org-{id}` —
 * the library of its skills ([SkillDirectories.organization]). Moved aside in the request ([Tombstones]) and removed on
 * [ProjectCleanup]'s thread, after its projects' own cleanups, writing one row in the platform's log with how it went.
 * Paths go to the server's log only.
 */
@Component
class OrganizationCleanup(
    private val directories: SkillDirectories,
    private val projectCleanup: ProjectCleanup,
    private val audit: AuditLogRepository,
) {
    private val mapper = ObjectMapper()

    /** Moves deleted organization [orgId]'s directory aside and has it removed in the background: what became of it now. */
    fun removeDirectory(
        orgId: UUID,
        name: String,
        by: String,
    ): ProjectDirectoryOutcome {
        val tombstone =
            try {
                val directory = directories.organization(orgId).toPath()
                if (!Files.exists(directory, LinkOption.NOFOLLOW_LINKS)) return ProjectDirectoryOutcome.MISSING
                Tombstones.moveAside(directory, "org-$orgId").also {
                    logger.info { "Moved the directory of deleted organization $orgId aside: $directory → $it" }
                }
            } catch (e: Exception) {
                logger.warn(e) { "Could not move the directory of deleted organization $orgId aside: ${e.message}" }
                return ProjectDirectoryOutcome.FAILED
            }
        projectCleanup.execute { finish(orgId, name, by, tombstone) }
        return ProjectDirectoryOutcome.MOVED_ASIDE
    }

    /** Removes [tombstone] and writes the platform log's row on it. Never throws: what fails is logged. */
    internal fun finish(
        orgId: UUID,
        name: String,
        by: String,
        tombstone: Path,
    ) {
        try {
            val removed = Tombstones.remove(tombstone)
            val summary = "Cleanup of organization $name finished: ${if (removed) "directory removed" else "directory not removed"}"
            audit.save(
                AuditLog(
                    username = by,
                    action = CLEANUP_ACTION,
                    module = "platform",
                    targetEntity = AuditNote.ORGANIZATION,
                    targetId = orgId.toString(),
                    outcome = if (removed) AuditOutcome.SUCCESS else AuditOutcome.FAILURE,
                    details = mapper.writeValueAsString(mapOf("summary" to summary, "warnings" to emptyList<String>())),
                ),
            )
            logger.info { summary }
        } catch (e: Exception) {
            logger.error(e) { "Cleanup of deleted organization $orgId failed: ${e.message}" }
        }
    }

    companion object {
        /** The platform log's action of a deleted organization's cleanup that finished. */
        const val CLEANUP_ACTION = "delete-organization-cleanup"
    }
}
