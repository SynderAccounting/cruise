package com.synder.cruise.delivery.github.webhook.service

import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.config.GitHubOrgName
import com.synder.cruise.delivery.github.GitHubIntakeSettings
import com.synder.cruise.delivery.github.service.GitHubIssueIntakeService
import com.synder.cruise.delivery.github.webhook.GitHubWebhookSignature
import com.synder.cruise.delivery.github.webhook.domain.GitHubAppInstallation
import com.synder.cruise.delivery.github.webhook.domain.GitHubWebhookDelivery
import com.synder.cruise.delivery.github.webhook.repository.GitHubAppInstallationRepository
import com.synder.cruise.delivery.github.webhook.repository.GitHubWebhookDeliveryRepository
import com.synder.cruise.delivery.service.DeliveryService
import com.synder.cruise.integration.CredentialResolver
import com.synder.cruise.settings.domain.PlatformSettingKeys
import com.synder.cruise.tenancy.Tenancy
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantContext
import jakarta.annotation.PreDestroy
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import mu.KotlinLogging
import org.springframework.context.annotation.Lazy
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.stereotype.Service

private val logger = KotlinLogging.logger {}

/**
 * The GitHub App's webhook: an issue event in a repository the app is installed on makes each project of the
 * organization connected to that installation ([GitHubAppInstallation]) that takes the repository's issues and has
 * [DeliverySettingKeys.GITHUB_INTAKE_WEBHOOKS] on run its GitHub pass ([GitHubIssueIntakeService.webhookPass]). A burst makes
 * one pass a few seconds after the first, passes of a project are at least [MIN_INTERVAL] apart, and a pass that finds
 * another intake running retries later. Passes run on a few threads so a slow project holds up no other. The scheduled
 * poll stays as the net for a lost delivery.
 *
 * Only a delivery signed with the platform's secret ([PlatformSettingKeys.GITHUB_APP_WEBHOOK_SECRET]) counts; with no
 * secret set the portal takes none. Each one taken is recorded by delivery id ([GitHubWebhookDelivery]), so a
 * redelivery is taken once. A delivery of an installation no organization connected does nothing: only the
 * installation tells whose a repository is, never its owner's name, which any project may set. An installation
 * `deleted` event disconnects it.
 */
@Service
class GitHubWebhooksService(
    private val credentials: CredentialResolver,
    private val deliveries: GitHubWebhookDeliveryRepository,
    private val installations: GitHubAppInstallationRepository,
    private val tenancy: Tenancy,
    private val settings: DeliverySettingsResolver,
    private val intakeSettings: GitHubIntakeSettings,
    // Lazy: both sit upstream of much of what the webhook leads to.
    @Lazy private val deliveryService: DeliveryService,
    @Lazy private val gitHubIssueIntakeService: GitHubIssueIntakeService,
    private val objectMapper: ObjectMapper,
) {
    private val threads = AtomicInteger()
    private val runner: ScheduledExecutorService =
        Executors.newScheduledThreadPool(THREADS) { r -> Thread(r, "github-webhooks-${threads.incrementAndGet()}").apply { isDaemon = true } }

    private val pending: MutableSet<UUID> = ConcurrentHashMap.newKeySet()

    private val lastStarted = ConcurrentHashMap<UUID, Instant>()

    sealed interface Outcome {
        /** No secret is set: the portal takes no webhook. */
        data object NotSetUp : Outcome

        /** Not signed with the secret, or not signed at all. */
        data object BadSignature : Outcome

        /** Signed, but without GitHub's event or delivery id. */
        data object Incomplete : Outcome

        /** A delivery taken before, sent again. */
        data object Duplicate : Outcome

        /** Taken; [projects] projects run their pass for it (0 for an event no project waits for). */
        data class Taken(
            val projects: Int,
        ) : Outcome
    }

    fun configured(): Boolean = secret() != null

    private fun secret(): String? = credentials.resolveOrNull(PlatformSettingKeys.GITHUB_APP_WEBHOOK_SECRET)?.trim()?.ifEmpty { null }

    fun receive(
        event: String?,
        deliveryId: String?,
        signature: String?,
        body: ByteArray,
    ): Outcome {
        val secret = secret() ?: return Outcome.NotSetUp
        if (!GitHubWebhookSignature.isValid(secret, body, signature)) return Outcome.BadSignature
        if (event.isNullOrBlank() || deliveryId.isNullOrBlank()) return Outcome.Incomplete
        if (deliveries.existsByDeliveryId(deliveryId)) return Outcome.Duplicate
        val payload = runCatching { objectMapper.readTree(body) }.getOrNull()
        val action = payload?.path("action")?.textValue()
        val installationId =
            payload
                ?.path("installation")
                ?.path("id")
                ?.takeIf { it.isIntegralNumber }
                ?.asLong()
        val repository =
            payload
                ?.path("repository")
                ?.path("full_name")
                ?.textValue()
                ?.lowercase()
        if (event == INSTALLATION && action == DELETED && installationId != null && installations.deleteByInstallationId(installationId) > 0) {
            logger.info { "GitHub App installation $installationId was deleted on GitHub: disconnected" }
        }
        val projects =
            if (event == ISSUES && action in ISSUE_ACTIONS && repository != null && installationId != null) {
                dispatch(installationId, repository)
            } else {
                0
            }
        try {
            deliveries.save(
                GitHubWebhookDelivery(
                    deliveryId = deliveryId.take(100),
                    event = event.take(50),
                    action = action?.take(50),
                    installationId = installationId,
                    repository = repository?.take(200),
                    projects = projects,
                ),
            )
        } catch (e: DataIntegrityViolationException) {
            // The same delivery twice at once: the other wrote it down; its projects run once all the same.
            return Outcome.Duplicate
        }
        deliveries.deleteReceivedBefore(Instant.now().minus(KEEP))
        if (projects > 0) logger.info { "GitHub webhook $event/$action for $repository: $projects project(s) run their GitHub pass" }
        return Outcome.Taken(projects)
    }

    /** Gives a pass to each project of the installation's organization that takes [repository] by webhook, unless pending. Returns how many. */
    private fun dispatch(
        installationId: Long,
        repository: String,
    ): Int {
        val orgId = installations.findByInstallationId(installationId)?.orgId ?: return 0
        val (owner, name) = repository.split('/', limit = 2).takeIf { it.size == 2 } ?: return 0
        val matching =
            tenancy.liveProjects().filter { tenant -> tenant.orgId == orgId && TenantContext.run(tenant) { takes(owner, name) } }
        matching.forEach(::schedule)
        return matching.size
    }

    private fun takes(
        owner: String,
        name: String,
    ): Boolean =
        try {
            intakeSettings.enabled() &&
                settings.getBoolean(DeliverySettingKeys.GITHUB_INTAKE_WEBHOOKS, false) &&
                GitHubOrgName.of(settings).equals(owner, ignoreCase = true) &&
                deliveryService.availableRepos().any { it.trim().equals(name, ignoreCase = true) }
        } catch (e: Exception) {
            logger.warn { "GitHub webhook: could not read project ${TenantContext.get()?.projectId}'s settings: ${e.message}" }
            false
        }

    private fun schedule(tenant: Tenant) {
        val projectId = tenant.projectId ?: return
        if (!pending.add(projectId)) return
        val earliest = lastStarted[projectId]?.plus(MIN_INTERVAL)
        val delay = maxOf(DEBOUNCE, earliest?.let { Duration.between(Instant.now(), it) } ?: Duration.ZERO)
        runner.schedule({ run(projectId) }, delay.toMillis(), TimeUnit.MILLISECONDS)
    }

    private fun run(projectId: UUID) {
        // The project as it is now: archived, or its organization inactive since the event, gets no pass.
        val tenant = tenancy.tenantOf(projectId)
        if (tenant == null) {
            pending.remove(projectId)
            return
        }
        // Off the list before the pass reads GitHub: an event during the pass brings another one after it.
        pending.remove(projectId)
        lastStarted[projectId] = Instant.now()
        val ran =
            try {
                TenantContext.run(tenant) { gitHubIssueIntakeService.webhookPass() }
            } catch (e: Exception) {
                logger.warn { "GitHub webhook pass failed for project $projectId: ${e.message}" }
                true
            }
        // Another intake of the project held it: retry later, unless an event asked meanwhile.
        if (!ran && pending.add(projectId)) runner.schedule({ run(projectId) }, BUSY_RETRY.toMillis(), TimeUnit.MILLISECONDS)
    }

    /** What the settings show of the webhook, from the organization's own installations only, never another's. */
    fun statusForProject(): WebhookStatus {
        val orgId = TenantContext.get()?.takeUnless { it.isPlatform }?.orgId
        val connected = orgId?.let { installations.findByOrgIdOrderByConnectedAtAsc(it) }.orEmpty().map { it.installationId }
        val org = GitHubOrgName.of(settings)
        val repositories = if (org == null) emptyList() else deliveryService.availableRepos().map { "$org/${it.trim()}".lowercase() }
        val last =
            if (connected.isEmpty() || repositories.isEmpty()) {
                null
            } else {
                deliveries.findFirstByInstallationIdInAndRepositoryInOrderByReceivedAtDesc(connected, repositories)
            }
        return WebhookStatus(
            configured = configured(),
            connected = connected.isNotEmpty(),
            lastEvent =
                last?.let {
                    WebhookEvent(event = it.event, action = it.action, repository = it.repository, receivedAt = it.receivedAt)
                },
            lastReceivedAt =
                connected
                    .takeIf { it.isNotEmpty() }
                    ?.let {
                        deliveries.findFirstByInstallationIdInOrderByReceivedAtDesc(
                            it,
                        )
                    }?.receivedAt,
        )
    }

    @PreDestroy
    fun shutdown() {
        runner.shutdownNow()
    }

    companion object {
        const val ISSUES = "issues"

        const val INSTALLATION = "installation"

        const val DELETED = "deleted"

        val ISSUE_ACTIONS = setOf("opened", "edited", "reopened", "labeled", "unlabeled", "closed", "deleted", "transferred")

        val DEBOUNCE: Duration = Duration.ofSeconds(3)

        /** The least time between two webhook passes of one project, so its GitHub token is not spent faster. */
        val MIN_INTERVAL: Duration = Duration.ofSeconds(30)

        val BUSY_RETRY: Duration = Duration.ofSeconds(15)

        const val THREADS = 4

        val KEEP: Duration = Duration.ofDays(30)
    }
}
