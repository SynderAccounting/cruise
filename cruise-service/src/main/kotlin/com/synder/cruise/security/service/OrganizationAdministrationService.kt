package com.synder.cruise.security.service

import com.synder.cruise.configuration.WebSocketSessions
import com.synder.cruise.delivery.domain.PhaseGroup
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.delivery.service.OrganizationSessionStops
import com.synder.cruise.integration.OutboundAddressPolicy
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.dto.AdminFirstProject
import com.synder.cruise.security.dto.AdminManager
import com.synder.cruise.security.dto.AdminOrganizationResponse
import com.synder.cruise.security.dto.AdminProjectCounts
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.shared.exception.NotFoundException
import com.synder.cruise.tenancy.domain.Organization
import com.synder.cruise.tenancy.domain.OrganizationStatus
import com.synder.cruise.tenancy.repository.OrgMemberRepository
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
import java.time.Instant
import java.util.UUID
import mu.KotlinLogging
import org.springframework.stereotype.Service
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate

private val logger = KotlinLogging.logger {}

/**
 * The platform's administration of organizations: every organization's metadata, and suspending, resuming,
 * allowing local sessions for one, setting how many it may run at once and exempting its work from the outbound address
 * checks. It names every organization and project it touches explicitly, never the request's tenant — a platform admin's
 * request runs as nobody, whatever their own organization and its state — and reads only tables
 * no tenant filters: organizations, projects, their members and accounts.
 *
 * A change is made on the organization's locked row ([OrganizationRepository.findByIdForUpdate]), in a transaction of its
 * own, which also reads the row the change answers: once it commits, nothing can turn it into a failure. Suspending stops,
 * once committed, what the organization runs on this server ([OrganizationSessionStops]) and closes its people's WebSocket
 * sessions, so their open pages stop streaming; its jobs and agents stop by the rules that read the status (`Tenancy`, the
 * agent filter, `LocalSessionPolicy`). A failure there is logged, never answered: suspending the organization again runs
 * them again.
 */
@Service
class OrganizationAdministrationService(
    private val organizations: OrganizationRepository,
    private val projects: ProjectRepository,
    private val members: OrgMemberRepository,
    private val users: UserRepository,
    private val sessions: OrganizationSessionStops,
    private val sockets: WebSocketSessions,
    private val addresses: OutboundAddressPolicy,
    private val tasks: DeliveryTaskRepository,
    transactionManager: PlatformTransactionManager,
) {
    private val transaction = TransactionTemplate(transactionManager)

    /** Every organization — those in [status] only, when it names one — by name. */
    fun list(status: OrganizationStatus?): List<AdminOrganizationResponse> {
        val chosen = organizations.findAll().filter { status == null || it.status == status }
        if (chosen.isEmpty()) return emptyList()
        val projectsOf = projects.findAll().groupBy { it.orgId }
        val membersOf = members.findAll().groupBy { it.orgId }
        val named =
            (
                chosen.mapNotNull { it.createdBy } +
                    membersOf.values
                        .flatten()
                        .filter { it.isManager }
                        .map { it.userId }
            ).distinct()
        val accounts = if (named.isEmpty()) emptyMap() else users.findAllById(named).associateBy { it.id!! }
        return chosen
            .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
            .map { organization ->
                val id = organization.id!!
                val own = projectsOf[id].orEmpty().sortedBy { it.createdAt }
                val first = own.firstOrNull { it.archivedAt == null }
                val people = membersOf[id].orEmpty()
                AdminOrganizationResponse(
                    id = id.toString(),
                    name = organization.name,
                    website = organization.website,
                    status = organization.status.name,
                    statusReason = organization.statusReason,
                    statusChangedAt = organization.statusChangedAt,
                    localSessions = organization.localSessions,
                    qaEnabled = organization.qaEnabled,
                    outboundExempt = organization.outboundExempt,
                    engineSubscriptions = organization.engineSubscriptions,
                    sessionLimit = organization.sessionLimit,
                    projects = AdminProjectCounts(live = own.count { it.archivedAt == null }, archived = own.count { it.archivedAt != null }),
                    firstProject = first?.let { AdminFirstProject(name = it.name, key = it.key) },
                    members = people.size,
                    managers =
                        people
                            .filter { it.isManager }
                            .mapNotNull { accounts[it.userId] }
                            .map { AdminManager(name = nameOf(it), email = it.email) }
                            .sortedBy { it.name.lowercase() },
                    createdAt = organization.createdAt,
                    createdBy = organization.createdBy?.let { accounts[it]?.email },
                )
            }
    }

    /**
     * Suspends organization [id] for [reason], as [by]: its people see only that it is suspended, its jobs and agents stop,
     * and what it runs on this server is stopped. Only an active organization is suspended: refused (409) for one pending
     * or archived — resuming makes it active, which it never was or no longer is. One suspended already stays as it was
     * suspended — its reason and when — and what it runs here is stopped again: a suspend whose stops did not all run is
     * finished by suspending it again. An unknown one is not found (404).
     */
    fun suspend(
        id: UUID,
        reason: String?,
        by: String,
    ): AdminOrganizationResponse {
        val why = reason?.trim()?.takeIf { it.isNotEmpty() && it.length <= REASON_MAX_LENGTH } ?: throw IllegalArgumentException(REASON_PROBLEM)
        var again = false
        val suspended =
            change(id, by) { organization ->
                again = organization.status == OrganizationStatus.SUSPENDED
                check(again || organization.status == OrganizationStatus.ACTIVE) {
                    "${organization.name} is ${organization.status.name.lowercase()}: only an active organization can be suspended"
                }
                if (!again) {
                    organization.status = OrganizationStatus.SUSPENDED
                    organization.statusReason = why
                }
                !again
            }
        stopWhatItRuns(id)
        logger.info { "Suspended organization ${suspended.name} ($id) by $by${if (again) ", again" else ""}" }
        return suspended
    }

    /** Resumes organization [id], as [by]: ACTIVE again, its reason cleared. Refused (409) unless it is suspended. */
    fun resume(
        id: UUID,
        by: String,
    ): AdminOrganizationResponse {
        val resumed =
            change(id, by) { organization ->
                check(organization.status == OrganizationStatus.SUSPENDED) { "${organization.name} is not suspended" }
                organization.status = OrganizationStatus.ACTIVE
                organization.statusReason = null
                true
            }
        logger.info { "Resumed organization ${resumed.name} ($id) by $by" }
        return resumed
    }

    /**
     * Lets organization [id]'s sessions run on this server, or not ([enabled]) — read at every local start, so it counts at
     * the next one; sessions running now finish.
     */
    fun setLocalSessions(
        id: UUID,
        enabled: Boolean,
        by: String,
    ): AdminOrganizationResponse {
        val changed =
            change(id, by, stamped = false) { organization ->
                (organization.localSessions != enabled).also { organization.localSessions = enabled }
            }
        logger.info { "Local sessions of organization ${changed.name} ($id) ${if (enabled) "on" else "off"}, by $by" }
        return changed
    }

    /**
     * Lets organization [id]'s work reach any address — a host on our own network, plain http, its own git server — or
     * holds it to public https addresses again ([enabled] false), as [by]: [OutboundAddressPolicy] reads it at the next
     * request. A self-service organization's stays off unless the platform trusts it.
     */
    fun setOutboundExempt(
        id: UUID,
        enabled: Boolean,
        by: String,
    ): AdminOrganizationResponse {
        val changed =
            change(id, by, stamped = false) { organization ->
                (organization.outboundExempt != enabled).also { organization.outboundExempt = enabled }
            }
        addresses.forget(id)
        logger.info { "Outbound address checks of organization ${changed.name} ($id) ${if (enabled) "off (exempt)" else "on"}, by $by" }
        return changed
    }

    /**
     * Lets organization [id]'s projects run Codex and Gemini by subscription — a login kept on this server — or holds them to
     * their API keys again ([enabled] false), as [by]: read at the next start and the next save of
     * `delivery.engine-auth` ([com.synder.cruise.delivery.engine.EngineSubscriptionPolicy]). A self-service
     * organization's stays off unless the platform allows it.
     */
    fun setEngineSubscriptions(
        id: UUID,
        enabled: Boolean,
        by: String,
    ): AdminOrganizationResponse {
        val changed =
            change(id, by, stamped = false) { organization ->
                (organization.engineSubscriptions != enabled).also { organization.engineSubscriptions = enabled }
            }
        logger.info { "Codex and Gemini by subscription of organization ${changed.name} ($id) ${if (enabled) "allowed" else "not allowed"}, by $by" }
        return changed
    }

    /**
     * Gives organization [id] QA — the phases Preparation, Testing and Test result after Review, with the QA role, the QA
     * settings and the QA agents — or takes it away ([enabled] false), as [by]. Read wherever QA is asked about
     * ([com.synder.cruise.delivery.service.QaFeature]), so it counts at the next request: from then on a new task of
     * the organization gets the phases its issue type names, or ends at Review.
     *
     * Taking QA away is refused (409) while a task of the organization sits in a QA phase: with QA off nothing moves it
     * on from there, and no page would show where it is.
     */
    fun setQa(
        id: UUID,
        enabled: Boolean,
        by: String,
    ): AdminOrganizationResponse {
        if (!enabled) {
            QaSwitchRefusal.of(tasks.keysInPhasesOfOrganization(id, PhaseGroup.QA.phases.map { it.name }))?.let { throw IllegalStateException(it) }
        }
        val changed =
            change(id, by, stamped = false) { organization ->
                (organization.qaEnabled != enabled).also { organization.qaEnabled = enabled }
            }
        logger.info { "QA of organization ${changed.name} ($id) ${if (enabled) "on" else "off"}, by $by" }
        return changed
    }

    /**
     * Sets how many agent sessions organization [id] may hold at once on this server, of its own — [limit], 1 or more — or
     * none of its own ([limit] null): the server's limit alone. As [by]. Read at the next claim of
     * a slot ([com.synder.cruise.delivery.service.OrganizationSessionLimits]): sessions running now finish, and a
     * lower limit only holds back the next starts. One above the server's limit is held to the server's. Below 1 is a bad
     * request (400): an organization that may run nothing here is one whose local sessions are off.
     */
    fun setSessionLimit(
        id: UUID,
        limit: Int?,
        by: String,
    ): AdminOrganizationResponse {
        require(limit == null || limit >= 1) { SESSION_LIMIT_PROBLEM }
        val changed =
            change(id, by, stamped = false) { organization ->
                (organization.sessionLimit != limit).also { organization.sessionLimit = limit }
            }
        logger.info { "Session limit of organization ${changed.name} ($id) ${limit ?: "the server's alone"}, by $by" }
        return changed
    }

    /** [id] as [list] shows it. */
    fun row(id: UUID): AdminOrganizationResponse =
        list(null).firstOrNull { it.id == id.toString() } ?: throw NotFoundException("Organization not found: $id")

    /**
     * Applies [apply] to organization [id]'s locked row in a transaction of its own, saving it when [apply] says it changed
     * it — with when its status changed and who changed it ([by]) when [stamped] — and answers its row as [list] shows it,
     * read in the same transaction.
     */
    private fun change(
        id: UUID,
        by: String,
        stamped: Boolean = true,
        apply: (Organization) -> Boolean,
    ): AdminOrganizationResponse =
        transaction.execute {
            val organization = organizations.findByIdForUpdate(id) ?: throw NotFoundException("Organization not found: $id")
            if (apply(organization)) {
                if (stamped) {
                    organization.statusChangedAt = Instant.now()
                    organization.statusChangedBy = users.findByEmail(by)?.id
                }
                organizations.save(organization)
            }
            row(id)
        }!!

    /**
     * Stops what organization [id] runs on this server and closes its people's WebSocket sessions — its suspend is committed
     * by then: a failure is logged, never thrown, and suspending it again runs this again.
     */
    private fun stopWhatItRuns(id: UUID) {
        val stopped =
            try {
                sessions.stopLocalSessions(id)
            } catch (e: Exception) {
                logger.warn(e) { "Organization $id is suspended, but its sessions were not all stopped: ${e.message}. Suspend it again to retry" }
                0
            }
        val closed =
            try {
                closeSocketsOf(id)
            } catch (e: Exception) {
                logger.warn(e) { "Organization $id is suspended, but its people's WebSocket sessions were not closed: ${e.message}" }
                0
            }
        logger.info { "Organization $id: stopped $stopped session(s), closed $closed WebSocket session(s)" }
    }

    /** Closes the WebSocket sessions of organization [id]'s people; answers how many. */
    private fun closeSocketsOf(id: UUID): Int {
        val people = members.findByOrgId(id).map { it.userId }
        if (people.isEmpty()) return 0
        return users.findAllById(people).sumOf { user ->
            try {
                sockets.closeAllOf(user.email)
            } catch (e: Exception) {
                logger.warn(e) { "Could not close the WebSocket sessions of ${user.email}: ${e.message}" }
                0
            }
        }
    }

    private fun nameOf(user: User): String = listOfNotNull(user.firstName, user.lastName).joinToString(" ").ifEmpty { user.email }

    private companion object {
        /** `organizations.status_reason` is varchar(500). */
        const val REASON_MAX_LENGTH = 500

        const val REASON_PROBLEM = "The reason is 1 to 500 characters"

        const val SESSION_LIMIT_PROBLEM = "The limit is 1 or more, or none for the server's limit alone"
    }
}
