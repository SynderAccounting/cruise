package com.synder.cruise.delivery.service

import com.synder.cruise.configuration.AccessLossWorkPool
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.security.service.OrganizationClosed
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantContext
import com.synder.cruise.tenancy.repository.ProjectRepository
import java.util.UUID
import mu.KotlinLogging
import org.springframework.scheduling.annotation.Async
import org.springframework.stereotype.Component
import org.springframework.transaction.event.TransactionalEventListener

private val logger = KotlinLogging.logger {}

/**
 * Stops the phases an organization runs on this server now — a platform admin suspended it, or its last member
 * left and closed it ([OrganizationClosed]). Each of its projects
 * is visited as itself — its tenant named explicitly, whatever the request runs as — and every task whose phase has a
 * session running here, or a start being prepared, is stopped the way the card's Stop stops it ([DeliveryService.stopPhase]):
 * the session killed, FAILED with a line saying who stopped it. A phase an external agent runs is left to its lease: the
 * agent is refused from now on. A task that cannot be stopped is logged, and the next one goes on.
 */
@Component
class OrganizationSessionStops(
    private val projects: ProjectRepository,
    private val tasks: DeliveryTaskRepository,
    private val sessions: AgentSessionManager,
    private val phaseStarts: PhaseStarts,
    private val deliveryService: DeliveryService,
) {
    /** Stops organization [orgId]'s phases running on this server; answers how many it stopped. */
    fun stopLocalSessions(orgId: UUID): Int =
        projects.findByOrgIdOrderByCreatedAtAsc(orgId).sumOf { project ->
            try {
                TenantContext.run(Tenant(orgId, project.id, project.storageKey)) { stopIn(project.key) }
            } catch (e: Exception) {
                logger.warn(e) { "Could not stop the sessions of project ${project.key} (${project.id}): ${e.message}" }
                0
            }
        }

    /**
     * Stops what organization [OrganizationClosed.orgId] ran here, once its closing commits. On a thread of its own: the leave
     * is answered meanwhile, and each stop writes in a transaction of its own, never in the closing one that has ended. The
     * thread is one of [AccessLossWorkPool]'s, which never refuses work: the shared pool may be full. A failure is logged.
     */
    @Async(AccessLossWorkPool.NAME)
    @TransactionalEventListener
    fun closed(event: OrganizationClosed) {
        try {
            val stopped = stopLocalSessions(event.orgId)
            logger.info { "Organization ${event.orgId} is closed: stopped $stopped session(s)" }
        } catch (e: Exception) {
            logger.warn(e) { "Organization ${event.orgId} is closed, but its sessions were not all stopped: ${e.message}" }
        }
    }

    /** Stops the open project's phases running here; answers how many it stopped. */
    private fun stopIn(projectKey: String): Int =
        tasks
            .findIdsByPhaseStatus(PhaseStatus.RUNNING)
            .filter { sessions.isSessionActive(it) || phaseStarts.isPreparing(it) }
            .count { id ->
                try {
                    deliveryService.stopPhase(id)
                    true
                } catch (e: Exception) {
                    logger.warn(e) { "Could not stop task $id of project $projectKey: ${e.message}" }
                    false
                }
            }
}
