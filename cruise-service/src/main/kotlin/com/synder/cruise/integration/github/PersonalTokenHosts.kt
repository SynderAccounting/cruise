package com.synder.cruise.integration.github

import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.settings.domain.PlatformSettingKeys
import com.synder.cruise.sources.SourceSettings
import com.synder.cruise.tenancy.DomainLists
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantContext
import com.synder.cruise.tenancy.repository.ProjectRepository
import jakarta.annotation.PostConstruct
import java.net.URI
import java.util.UUID
import mu.KotlinLogging
import org.springframework.stereotype.Component

private val logger = KotlinLogging.logger {}

/**
 * Where a person's own GitHub token may go: GitHub's hosts as the platform lists them ([PlatformSettingKeys.GITHUB_TOKEN_HOSTS]),
 * never an address an organization chose.
 *
 * An organization sets its GitHub addresses itself — `sources.git`'s `apiUrl`, `graphqlUrl` and `cloneUrl` — checked only to
 * be public https. The work of a task runs under its owner's token, so an organization with an https server of its own could
 * have the token of everybody working on its tasks sent there. So a person's token is used for a project only while every
 * one of its GitHub addresses is a listed host ([refusalFor] answers null); otherwise the work runs under the organization's
 * own token, as for a person with none, and the task's log says why.
 *
 * It also tells git which hosts its credential helper may answer ([gitHosts]): the listed ones and the project's own clone
 * host — so a remote somebody pointed elsewhere in a repository's configuration gets no token from the portal's git.
 */
@Component
class PersonalTokenHosts(
    private val settings: DeliverySettingsResolver,
    private val sources: SourceSettings,
    private val projects: ProjectRepository,
) {
    @PostConstruct
    fun register() {
        GitCredentialHosts.provider = ::gitHosts
    }

    /** The hosts the platform lets a person's token reach, in lower case; none when the setting is empty or unreadable. */
    fun trusted(): Set<String> {
        val value = settings.getString(PlatformSettingKeys.GITHUB_TOKEN_HOSTS, "")
        if (value.isBlank()) return emptySet()
        return DomainLists.parse(value)?.toSet() ?: emptySet<String>().also {
            logger.warn { "${PlatformSettingKeys.GITHUB_TOKEN_HOSTS} is not a JSON array of host names: no person's token is sent anywhere" }
        }
    }

    /**
     * Why a person's own token may not be used for project [projectId]'s GitHub work — the host of one of its GitHub addresses
     * the platform does not list — or null when it may. Read in that project's own tenant; [projectId] null asks the current one.
     */
    fun refusalFor(projectId: UUID?): String? {
        val current = TenantContext.get()
        if (projectId == null || current?.projectId == projectId) return refusal()
        val project = projects.findById(projectId).orElse(null) ?: return refusal()
        return TenantContext.run(Tenant(project.orgId, project.id, project.storageKey)) { refusal() }
    }

    /** [refusalFor] the current tenant. */
    fun refusal(): String? {
        val allowed = trusted()
        val config = runCatching { sources.git() }.getOrNull() ?: return null
        val named = listOf(config.apiUrl, config.graphqlUrl, config.cloneUrlOf("org", "repo")).mapNotNull(::hostOf)
        val outside = named.firstOrNull { it !in allowed } ?: return null
        return "the project's GitHub address names $outside, which is not a GitHub host the platform lets a person's own token " +
            "reach (Platform settings → GitHub hosts for a person's own token)"
    }

    /** The hosts git's credential helper may hand a token to, space-separated: the listed ones and the project's clone host. */
    fun gitHosts(): String? {
        val clone = runCatching { sources.git().cloneUrlOf("org", "repo") }.getOrNull()?.let(::hostOf)
        val hosts = trusted() + listOfNotNull(clone)
        return hosts.takeIf { it.isNotEmpty() }?.joinToString(" ")
    }

    private fun hostOf(address: String): String? = runCatching { URI(address.trim()).host?.lowercase() }.getOrNull()?.takeIf { it.isNotEmpty() }
}
