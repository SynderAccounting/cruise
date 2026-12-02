package com.synder.cruise.skills.service

import com.synder.cruise.shared.files.AgentFiles
import java.io.File
import java.util.UUID
import mu.KotlinLogging
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.event.EventListener
import org.springframework.core.annotation.Order
import org.springframework.stereotype.Component

private val logger = KotlinLogging.logger {}

/**
 * At the portal's start, before a task's session is started again: each organization's staging directory emptied of what
 * a preview, an install, an update or a link that a stop cut short left there, and its library swept of what no collection
 * row keeps ([RevisionJanitor]) — no run is live yet, so a removal or an update before the stop is finished now. An
 * organization whose lock a change holds already is left to that change's own sweep. A failure is logged: it never stops
 * the start.
 */
@Component
class SkillLibraryStartup(
    private val skillDirectories: SkillDirectories,
    private val skillLibraryLock: SkillLibraryLock,
) {
    @Order(STARTUP_ORDER)
    @EventListener(ApplicationReadyEvent::class)
    fun onStartup() {
        try {
            val projects = skillDirectories.projectsDir()
            for (orgId in AgentFiles.list(projects, projects).mapNotNull(::organizationOf)) {
                skillLibraryLock.sweepWhenFree(orgId) { AgentFiles.clear(skillDirectories.staging(orgId), projects) }
            }
        } catch (e: Exception) {
            logger.warn { "Startup: the libraries of skills were not swept: ${e.message}" }
        }
    }

    private companion object {
        /** After the workspace janitor, before the reconcilers that start tasks' sessions again. */
        const val STARTUP_ORDER = 2

        /** The organization whose directory [dir] is, `.org-{organization id}`; null for any other. */
        fun organizationOf(dir: File): UUID? =
            dir.name
                .takeIf { it.startsWith(SkillDirectories.ORGANIZATION_PREFIX) }
                ?.removePrefix(SkillDirectories.ORGANIZATION_PREFIX)
                ?.let { runCatching { UUID.fromString(it) }.getOrNull() }
                ?.takeIf { AgentFiles.isDirectory(dir) }
    }
}
