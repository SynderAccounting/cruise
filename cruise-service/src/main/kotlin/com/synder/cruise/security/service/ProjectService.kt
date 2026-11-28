package com.synder.cruise.security.service

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.domain.PhaseGroup
import com.synder.cruise.delivery.process.ProjectHome
import com.synder.cruise.delivery.repository.DeliveryBugFixRepository
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.settings.domain.SettingsCategory
import com.synder.cruise.settings.domain.SettingsEntry
import com.synder.cruise.settings.repository.SettingsRepository
import com.synder.cruise.shared.exception.NotFoundException
import com.synder.cruise.sources.SourceSettingKeys
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantContext
import com.synder.cruise.tenancy.domain.Organization
import com.synder.cruise.tenancy.domain.Project
import com.synder.cruise.tenancy.domain.ProjectKeys
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
import java.io.File
import java.time.Instant
import java.util.UUID
import mu.KotlinLogging
import org.hibernate.exception.ConstraintViolationException
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.stereotype.Service
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate

private val logger = KotlinLogging.logger {}

/**
 * An organization's projects: making one, and — once made — renaming, archiving and restoring it. It knows no request: the
 * organization is a parameter, never the request's tenant, so the Projects page and the new-organization wizard
 * make a project the same way.
 *
 * A new project is its row and two settings rows of its own ([SEEDS]); every other setting is its organization's connection,
 * inherited, or the default in code. Its directory under the repositories' base is made once the row is committed, as the
 * new project: a failure there is said, never fatal — "Initialize repositories" makes it too.
 */
@Service
class ProjectService(
    private val projects: ProjectRepository,
    private val organizations: OrganizationRepository,
    private val settingsRows: SettingsRepository,
    private val settings: DeliverySettingsResolver,
    private val tasks: DeliveryTaskRepository,
    private val bugFixes: DeliveryBugFixRepository,
    transactionManager: PlatformTransactionManager,
) {
    /** The writes, each in a transaction of its own: what follows one — the directory — runs after its commit, as the project. */
    private val transaction = TransactionTemplate(transactionManager)

    /**
     * Makes project [name] with [key] in organization [orgId], as [createdBy]: its row with a directory name of its own, the
     * settings it starts with; then, committed, its directory. [key] is its address and never changes: refused (400) when it
     * breaks [ProjectKeys]' rules, and (409) when a project of the organization has it already — an archived one too — or
     * when a project made at the same moment took the directory name it was given (409, to try again). Refused (409) as
     * well when the organization has as many projects as it may ([ProjectCap], archived ones counted). Any other broken
     * constraint is let through as it is.
     */
    fun create(
        orgId: UUID,
        name: String,
        key: String,
        createdBy: UUID?,
    ): CreatedProject {
        val title = nameOf(name)
        ProjectKeys.problemWith(key)?.let { throw IllegalArgumentException(it) }
        val project =
            try {
                transaction.execute { insert(orgId, title, key, createdBy) }!!
            } catch (e: DataIntegrityViolationException) {
                throw when (violatedConstraint(e)) {
                    // Two managers making the same key at once: the second meets the first's row at its flush.
                    KEY_CONSTRAINT -> IllegalStateException(taken(key), e)
                    // A project made at the same moment was given the same directory name — the same key's, or another
                    // organization's that spells the same: another try is given the next name, or told the key is taken.
                    STORAGE_KEY_CONSTRAINT -> IllegalStateException(MADE_AT_THE_SAME_MOMENT, e)
                    else -> e
                }
            }
        settings.evict()
        val problem = makeDirectory(project)
        logger.info { "Created project ${project.key} (${project.id}) in organization $orgId, directory ${project.storageKey}" }
        return CreatedProject(project, problem)
    }

    /**
     * Renames project [projectId] of organization [orgId] — its name only: its key, its address, never changes. The
     * organization's row is locked first, as [archive] locks it: the project is read after an archive commits, never before.
     */
    fun rename(
        orgId: UUID,
        projectId: UUID,
        name: String,
    ): Project {
        val title = nameOf(name)
        return transaction.execute {
            lockOrganization(orgId)
            val project = projectOf(orgId, projectId)
            project.name = title
            projects.save(project)
        }!!
    }

    /**
     * Archives project [projectId] of organization [orgId], as [by]: nobody opens it, its background work stops, its agents
     * are refused; its tasks, directory and settings stay. Refused (409) for the organization's last live project, and while
     * any of its tasks has a phase running or being prepared or a bug fix running. The organization's row is locked first: two managers archiving
     * its last two projects at once take turns, and the second is refused.
     */
    fun archive(
        orgId: UUID,
        projectId: UUID,
        by: UUID?,
    ): Project =
        transaction.execute {
            val organization = lockOrganization(orgId)
            val project = projectOf(orgId, projectId)
            if (project.archivedAt != null) return@execute project
            check(projects.findByOrgIdAndArchivedAtIsNullOrderByCreatedAtAsc(orgId).any { it.id != projectId }) {
                "${project.name} is the last project of ${organization.name}: an organization keeps one at least"
            }
            val running = tasks.countRunningInProject(projectId) + bugFixes.countRunningInProject(projectId)
            check(running == 0L) { "Stop the ${if (running == 1L) "running session" else "$running running sessions"} of ${project.name} first" }
            project.archivedAt = Instant.now()
            project.archivedBy = by
            projects.save(project)
        }!!

    /**
     * Brings archived project [projectId] of organization [orgId] back: open to its people again, its background work too.
     * The organization's row is locked first, as [archive] locks it, so the two take turns.
     */
    fun restore(
        orgId: UUID,
        projectId: UUID,
    ): Project =
        transaction.execute {
            lockOrganization(orgId)
            val project = projectOf(orgId, projectId)
            project.archivedAt = null
            project.archivedBy = null
            projects.save(project)
        }!!

    /**
     * Switches QA off for project [projectId] of organization [orgId], or lets it follow the organization again ([enabled]):
     * a project has QA when its organization has it and the project was not switched off
     * ([com.synder.cruise.delivery.service.QaFeature]). Switching it off is refused (409) while a task of the project sits
     * in a QA phase. The organization's row is locked first, as the other changes of a project lock it.
     */
    fun setQa(
        orgId: UUID,
        projectId: UUID,
        enabled: Boolean,
    ): Project =
        transaction.execute {
            lockOrganization(orgId)
            val project = projectOf(orgId, projectId)
            if (project.qaEnabled == enabled) return@execute project
            if (!enabled) {
                QaSwitchRefusal
                    .of(
                        tasks.keysInPhasesOfProject(projectId, PhaseGroup.QA.phases.map { it.name }),
                    )?.let { throw IllegalStateException(it) }
            }
            project.qaEnabled = enabled
            projects.save(project)
        }!!

    /** Organization [orgId]'s row, locked until the transaction ends: archive, rename and restore take turns behind it. */
    private fun lockOrganization(orgId: UUID): Organization =
        organizations.findByIdForUpdate(orgId) ?: throw NotFoundException("Organization not found: $orgId")

    /** Project [projectId] when it is organization [orgId]'s; another organization's is not found, as one that does not exist. */
    private fun projectOf(
        orgId: UUID,
        projectId: UUID,
    ): Project = projects.findById(projectId).orElse(null)?.takeIf { it.orgId == orgId } ?: throw NotFoundException("Project not found: $projectId")

    private fun insert(
        orgId: UUID,
        name: String,
        key: String,
        createdBy: UUID?,
    ): Project {
        // Locked first, as archive and rename lock it: two creates at the cap take turns, and the second counts the first's.
        val organization = lockOrganization(orgId)
        val count = projects.countByOrgId(orgId)
        val cap = ProjectCap.of(settings)
        check(count < cap) { ProjectCap.refusal(organization.name, count, cap) }
        check(!projects.existsByOrgIdAndKey(orgId, key)) { taken(key) }
        val storageKey = ProjectKeys.storageKey(organization.slug, key, projects::existsByStorageKey)
        val project = projects.saveAndFlush(Project(orgId = orgId, key = key, name = name, storageKey = storageKey, createdBy = createdBy))
        settingsRows.saveAll(SEEDS.map { it.rowOf(project) })
        return project
    }

    /** Why [project]'s directory is missing; null while it is there — and for the root project's (the base itself) and an archived one's. */
    fun directoryProblem(project: Project): String? {
        if (project.storageKey.isEmpty() || project.archivedAt != null) return null
        return if (directoryOf(project).isDirectory) null else missing(project)
    }

    /**
     * Makes [project]'s directory and its home inside it (`.home`, [ProjectHome]); null once the directory is there, else
     * why it is not. The project is committed by then: a failure here — reading the repositories' base, making the
     * directory — is logged and said, never thrown. A home that could not be made is made again at the next start, and by
     * the project's first run.
     */
    private fun makeDirectory(project: Project): String? {
        val made =
            try {
                val directory = directoryOf(project)
                (directory.isDirectory || directory.mkdirs()).also { made ->
                    if (!made) logger.warn { "Project ${project.key} (${project.id}): could not create its directory $directory" }
                    val home = File(directory, ProjectHome.HOME_DIR)
                    if (made && !home.isDirectory && !home.mkdirs()) {
                        logger.warn { "Project ${project.key} (${project.id}): could not create its home $home" }
                    }
                }
            } catch (e: Exception) {
                logger.warn(e) { "Project ${project.key} (${project.id}): could not create its directory: ${e.message}" }
                false
            }
        return if (made) null else missing(project)
    }

    /** Where [project]'s missing directory is under the repositories' base: the server's own paths are not a manager's. */
    private fun missing(project: Project) = "Directory not created: ${DeliverySettingsResolver.PROJECTS_DIR}/${project.storageKey}"

    /** [project]'s own directory: the repositories' base as the project reads it — `{base}/.projects/{storage key}`. */
    private fun directoryOf(project: Project): File =
        TenantContext.run(Tenant(project.orgId, project.id, project.storageKey)) {
            File(settings.getString(DeliverySettingKeys.REPOS_BASE_PATH, DEFAULT_REPOS_BASE))
        }

    private fun taken(key: String) = "Another project of this organization has the key '$key'"

    /** The constraint [e] says was broken, as the database names it; null when it names none. */
    private fun violatedConstraint(e: DataIntegrityViolationException): String? =
        generateSequence<Throwable>(e) { it.cause }.filterIsInstance<ConstraintViolationException>().firstOrNull()?.constraintName

    /** A settings row every new project starts with, on the project's own level. */
    private data class Seed(
        val key: String,
        val value: String,
        val description: String,
    ) {
        fun rowOf(project: Project) =
            SettingsEntry(
                key = key,
                value = value,
                category = SettingsCategory.DELIVERY_SETTING,
                description = description,
                orgId = project.orgId,
                projectId = project.id,
            )
    }

    companion object {
        /** `projects.name` is varchar(200). */
        const val NAME_MAX_LENGTH = 200

        /** A project's [name] trimmed; throws [IllegalArgumentException] (400) when it is empty or too long. */
        fun nameOf(name: String): String =
            name.trim().also { require(it.isNotEmpty() && it.length <= NAME_MAX_LENGTH) { "A project's name is 1 to $NAME_MAX_LENGTH characters" } }

        /** The repositories' base when no setting names one — what every reader of the setting falls back to. */
        private const val DEFAULT_REPOS_BASE = "/opt/repos"

        /** A project's key, unique in its organization. */
        private const val KEY_CONSTRAINT = "uq_projects_org_key"

        /** A project's directory name, unique across every organization. */
        private const val STORAGE_KEY_CONSTRAINT = "uq_projects_storage_key"

        private const val MADE_AT_THE_SAME_MOMENT = "Another project was being created at the same moment: try again"

        /**
         * The settings rows a new project starts with. `sources.phases` as seeded: a card cannot add a
         * missing row, and a phase that finds none warns every time. The Jira sync off: on by default, it would fail every 15
         * minutes on the Jira project the new project has not chosen yet — or take the issues of one another project syncs.
         */
        private val SEEDS =
            listOf(
                Seed(
                    SourceSettingKeys.PHASES,
                    """{"read":"off","waitSeconds":300}""",
                    "Whether the phases read the snapshot of a task's sources besides the Jira excerpt: off (the excerpt alone, as " +
                        "before), per-task (the tasks switched on, on their Sources tab), or all; and how many seconds a phase without " +
                        "a finished snapshot waits for one before it reads the excerpt alone.",
                ),
                Seed(DeliverySettingKeys.JIRA_SYNC_ENABLED, "false", "Master switch for the periodic Jira sync"),
            )

        /** The keys [SEEDS] writes: a new project's settings rows, and no others. */
        val SEEDED_KEYS: List<String> = SEEDS.map { it.key }
    }
}
