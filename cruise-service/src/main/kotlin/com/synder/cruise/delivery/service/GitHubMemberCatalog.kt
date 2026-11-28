package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.config.GitHubOrgName
import com.synder.cruise.delivery.config.RepoNames
import com.synder.cruise.integration.github.GitHubClient
import com.synder.cruise.integration.github.GitHubMember
import com.synder.cruise.tenancy.TenantContext
import java.time.Duration
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import mu.KotlinLogging
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Component

private val logger = KotlinLogging.logger {}

/**
 * Who the reviewer pickers may offer, held for a short window.
 *
 * Two sources, unioned, because neither is sufficient on its own. The organization's members are the obvious
 * list — but GitHub shows them only to an account that is itself a member, and the portal's account is an
 * outside collaborator, so in production that source answered 200 with an empty array. The collaborators of
 * the configured repositories are the other half, and arguably the truer one: GitHub only accepts a review
 * request from an account with access to the repository, and the reviewer bots live there and in no
 * organization at all.
 *
 * The settings screen renders three pickers off one list, so it is read once per window rather than once per
 * picker. Modelled on [JiraLabelCatalog], down to the rule that matters most: neither a failure nor an empty
 * answer is ever cached, because remembering either as "there is nobody here" would leave every picker blank
 * for the rest of the window — including the window right after somebody fixes the access.
 */
@Component
class GitHubMemberCatalog(
    private val settings: DeliverySettingsResolver,
    /** Takes the org and answers its members; the lambdas are what the tests hand fake lists to. */
    private val orgMembers: (String) -> List<GitHubMember>,
    /** Takes the org and one repository, and answers who can review in it. */
    private val repoCollaborators: (String, String) -> List<GitHubMember>,
) {
    /** The one Spring uses. */
    @Autowired
    constructor(
        settings: DeliverySettingsResolver,
        gitHubClient: GitHubClient,
    ) : this(
        settings,
        { org -> gitHubClient.listOrgMembers(org) },
        { org, repo -> gitHubClient.listRepoCollaborators(org, repo) },
    )

    private data class Cached(
        val org: String,
        val repos: List<String>,
        val people: List<GitHubMember>,
        val at: Instant,
    )

    /** Lists by project: a project may read GitHub with a token, or an organization, of its own ([TenantContext.cacheScope]). */
    private val cached = ConcurrentHashMap<String, Cached>()

    fun members(): GitHubMemberList {
        val bot =
            settings
                .getString(DeliverySettingKeys.BOT_GITHUB_LOGIN, "")
                .trim()
                .removePrefix("@")
                .takeIf { it.isNotEmpty() }
        // No GitHub organization, nobody to list: the picker says what to set, as it says any other reason it has nobody.
        val org =
            GitHubOrgName.of(settings)
                ?: return GitHubMemberList(members = emptyList(), failed = true, botLogin = bot, problem = GitHubOrgName.NOT_SET)
        val repos = RepoNames.configured(settings)

        val scope = TenantContext.cacheScope()
        val hit = cached[scope]
        if (hit != null && hit.org == org && hit.repos == repos && Duration.between(hit.at, Instant.now()) < TTL) {
            return GitHubMemberList(members = hit.people, botLogin = bot)
        }

        // Keyed by lowercase login: GitHub compares logins case-insensitively, and the same person routinely
        // appears in the org list and in several repositories.
        val collected = linkedMapOf<String, GitHubMember>()
        var anyFailure = false

        fun take(
            what: String,
            read: () -> List<GitHubMember>,
        ) {
            try {
                read().forEach { person ->
                    if (person.login.isNotBlank()) collected.putIfAbsent(person.login.lowercase(), person)
                }
            } catch (e: Exception) {
                // One unreadable source must not cost the others: a repository the token cannot see is a
                // normal state of affairs, and the union is still worth offering without it. Never silent.
                anyFailure = true
                logger.warn { "GitHub $what unavailable: ${e.message}" }
            }
        }

        take("members of $org") { orgMembers(org) }
        repos.forEach { repo -> take("collaborators of $org/$repo") { repoCollaborators(org, repo) } }

        val people = collected.values.sortedBy { it.login.lowercase() }
        if (people.isNotEmpty()) {
            cached[scope] = Cached(org, repos, people, Instant.now())
            return GitHubMemberList(members = people, botLogin = bot)
        }

        // Nothing anywhere. Distinguish the two ways of getting here, because they need different actions:
        // something erroring is an outage or a dead token, while everything answering "nobody" is a
        // permission answer wearing a success costume — GitHub's reply to a requester who may not look.
        if (anyFailure) {
            return GitHubMemberList(
                members = emptyList(),
                failed = true,
                botLogin = bot,
                problem = "Could not read the people of $org from GitHub.",
            )
        }
        logger.warn { "GitHub showed no people for $org across ${repos.size} repositories" }
        return GitHubMemberList(
            members = emptyList(),
            botLogin = bot,
            problem =
                "GitHub showed nobody for $org — neither the organization's members (the portal token's " +
                    "account may not be a member) nor the collaborators of the ${repos.size} configured " +
                    "repositories. Check what that token can see.",
        )
    }

    companion object {
        /** Long enough that opening the settings screen costs one GitHub read; short enough that a new hire appears. */
        private val TTL = Duration.ofMinutes(10)
    }
}
