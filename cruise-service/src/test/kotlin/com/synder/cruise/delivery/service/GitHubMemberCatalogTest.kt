package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.config.GitHubOrgName
import com.synder.cruise.integration.github.GitHubMember
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantContext
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.Mockito.`when`
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.quality.Strictness

/**
 * The reviewer pickers' data source. Opening the settings screen renders three pickers, so GitHub must be
 * read once and reused — and neither an outage nor a permission gap may be remembered as "there is nobody
 * here", which would leave every picker blank until a restart.
 *
 * Two sources, unioned, because either one alone can come back empty in a legitimate setup: a portal account
 * that is an outside collaborator rather than an organization member sees no members at all (production,
 * 2026-08-21), while the collaborator lists of the configured repositories are exactly the people GitHub will
 * accept as reviewers.
 */
@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class GitHubMemberCatalogTest {
    @Mock
    lateinit var settings: DeliverySettingsResolver

    private val members = listOf(member("carol"), member("alice"), member("bob"))

    @BeforeEach
    fun stubSettings() {
        stubOrg("acme-org")
        stubBot("@cruise-bot")
        stubRepos(emptyList())
    }

    @Test
    fun `the people come back sorted by login, whatever order GitHub sent`() {
        val catalog = catalog()

        assertThat(catalog.members().members.map { it.login }).containsExactly("alice", "bob", "carol")
        assertThat(catalog.members().failed).isFalse()
    }

    /** Neither source is complete on its own, so the picker offers both as one list. */
    @Test
    fun `organization members and repository collaborators are one list`() {
        stubRepos(listOf("backend", "web"))
        val catalog =
            catalog(
                orgMembers = { listOf(member("bob")) },
                repoCollaborators = { _, repo ->
                    if (repo == "backend") listOf(member("dave"), member("build-bot")) else listOf(member("erin"))
                },
            )

        assertThat(catalog.members().members.map { it.login })
            .containsExactly("bob", "build-bot", "dave", "erin")
    }

    /** The same person in both sources is one row, and GitHub compares logins case-insensitively. */
    @Test
    fun `somebody in both sources appears once`() {
        stubRepos(listOf("backend"))
        val catalog =
            catalog(
                orgMembers = { listOf(member("Alice")) },
                repoCollaborators = { _, _ -> listOf(member("alice"), member("dave")) },
            )

        assertThat(catalog.members().members.map { it.login }).containsExactly("Alice", "dave")
    }

    /**
     * The production case that sent this back for a fix: the portal account is an outside collaborator, so
     * the organization shows it nobody. That is not a problem as long as the repositories answer.
     */
    @Test
    fun `an organization the token cannot see is fine when the repositories answer`() {
        stubRepos(listOf("backend"))
        val catalog =
            catalog(
                orgMembers = { emptyList() },
                repoCollaborators = { _, _ -> listOf(member("dave")) },
            )

        val answer = catalog.members()

        assertThat(answer.members.map { it.login }).containsExactly("dave")
        assertThat(answer.problem).isNull()
        assertThat(answer.failed).isFalse()
    }

    /** One unreadable repository must not cost the whole list — it is logged and skipped. */
    @Test
    fun `a repository that cannot be read is skipped, the rest still count`() {
        stubRepos(listOf("secret", "backend"))
        val catalog =
            catalog(
                orgMembers = { emptyList() },
                repoCollaborators = { _, repo ->
                    if (repo == "secret") throw RuntimeException("404 Not Found") else listOf(member("dave"))
                },
            )

        assertThat(catalog.members().members.map { it.login }).containsExactly("dave")
    }

    /**
     * GitHub answers a requester who may not see an organization's members with 200 and an empty array —
     * the very same response a genuinely empty organization would give. Saying "nobody" would present a
     * permission problem as the truth, which is exactly what shipped and had to be fixed.
     */
    @Test
    fun `nobody anywhere is reported as a problem, not as an empty organization`() {
        stubRepos(listOf("backend"))
        val catalog = catalog(orgMembers = { emptyList() }, repoCollaborators = { _, _ -> emptyList() })

        val answer = catalog.members()

        assertThat(answer.members).isEmpty()
        assertThat(answer.failed).isFalse()
        assertThat(answer.problem).contains("acme-org", "collaborator")
    }

    /** …and it is not remembered either: once the access is fixed, the next open must fill the picker. */
    @Test
    fun `an empty answer is not cached`() {
        var attempts = 0
        val catalog =
            catalog(
                orgMembers = {
                    attempts += 1
                    if (attempts == 1) emptyList() else members
                },
            )

        assertThat(catalog.members().members).isEmpty()
        assertThat(catalog.members().members).hasSize(3)
        assertThat(attempts).isEqualTo(2)
    }

    @Test
    fun `a usable list has no problem to report`() {
        assertThat(catalog().members().problem).isNull()
    }

    /** A project may read GitHub with a token of its own: another project with the same org and repositories reads its own. */
    @Test
    fun `each project's people come from its own reads`() {
        val web = Tenant(UUID.randomUUID(), UUID.randomUUID())
        val api = Tenant(web.orgId, UUID.randomUUID())
        var fetches = 0
        val catalog =
            catalog(
                orgMembers = {
                    fetches += 1
                    listOf(member(if (TenantContext.get() == web) "web-person" else "api-person"))
                },
            )

        assertThat(TenantContext.run(web) { catalog.members().members.map { it.login } }).containsExactly("web-person")
        assertThat(TenantContext.run(api) { catalog.members().members.map { it.login } }).containsExactly("api-person")
        assertThat(TenantContext.run(web) { catalog.members().members.map { it.login } }).containsExactly("web-person")
        assertThat(fetches).isEqualTo(2)
    }

    /** Three pickers on one screen must cost one GitHub read, not three. */
    @Test
    fun `the list is fetched once and reused`() {
        var fetches = 0
        val catalog =
            catalog(
                orgMembers = {
                    fetches += 1
                    members
                },
            )

        catalog.members()
        catalog.members()
        catalog.members()

        assertThat(fetches).isEqualTo(1)
    }

    /** The cache is per org: changing the setting must not keep serving the previous org's people. */
    @Test
    fun `changing the org setting re-reads GitHub`() {
        val asked = mutableListOf<String>()
        val catalog =
            catalog(
                orgMembers = { org ->
                    asked += org
                    members
                },
            )

        catalog.members()
        stubOrg("OtherOrg")
        catalog.members()

        assertThat(asked).containsExactly("acme-org", "OtherOrg")
    }

    /** The answer depends on the repository list too, so that list is part of what the cache is keyed on. */
    @Test
    fun `changing the repository list re-reads GitHub`() {
        val asked = mutableListOf<String>()
        val catalog =
            catalog(
                orgMembers = { members },
                repoCollaborators = { _, repo ->
                    asked += repo
                    emptyList()
                },
            )

        stubRepos(listOf("backend"))
        catalog.members()
        stubRepos(listOf("backend", "web"))
        catalog.members()

        assertThat(asked).containsExactly("backend", "backend", "web")
    }

    @Test
    fun `a GitHub failure answers an empty list marked failed, not a silent empty org`() {
        val catalog = catalog(orgMembers = { throw RuntimeException("502 Bad Gateway") })

        val answer = catalog.members()

        assertThat(answer.members).isEmpty()
        assertThat(answer.failed).isTrue()
        assertThat(answer.problem).contains("acme-org")
    }

    /** A failure must not be cached — the next open of the settings screen tries again. */
    @Test
    fun `a failed fetch is not remembered`() {
        var attempts = 0
        val catalog =
            catalog(
                orgMembers = {
                    attempts += 1
                    if (attempts == 1) throw RuntimeException("502") else members
                },
            )

        assertThat(catalog.members().failed).isTrue()
        assertThat(catalog.members().members).isNotEmpty()
        assertThat(attempts).isEqualTo(2)
    }

    /** The bot is never actually requested as a reviewer, so the picker has to be able to say so. */
    @Test
    fun `the bot login travels with the list, without the at sign`() {
        assertThat(catalog().members().botLogin).isEqualTo("cruise-bot")
    }

    @Test
    fun `no configured bot means no bot login, not an empty string`() {
        stubBot("")

        assertThat(catalog().members().botLogin).isNull()
    }

    /** No GitHub organization, nobody to list: the picker says where to set it, and GitHub is not asked. */
    @Test
    fun `with no GitHub organization the picker says where to set it, and GitHub is not asked`() {
        stubOrg(" ")
        var asked = false
        val catalog =
            catalog(
                orgMembers = {
                    asked = true
                    members
                },
            )

        val list = catalog.members()

        assertThat(list.members).isEmpty()
        assertThat(list.failed).isTrue()
        assertThat(list.problem).isEqualTo(GitHubOrgName.NOT_SET)
        assertThat(list.botLogin).isEqualTo("cruise-bot")
        assertThat(asked).isFalse()
    }

    /** Even a failed read must carry the bot login: the picker still shows already-saved chips. */
    @Test
    fun `a failed read still reports the bot login`() {
        val catalog = catalog(orgMembers = { throw RuntimeException("502") })

        assertThat(catalog.members().botLogin).isEqualTo("cruise-bot")
    }

    private fun catalog(
        orgMembers: (String) -> List<GitHubMember> = { members },
        repoCollaborators: (String, String) -> List<GitHubMember> = { _, _ -> emptyList() },
    ) = GitHubMemberCatalog(settings, orgMembers, repoCollaborators)

    // Stubbed on the literal defaults the catalog passes — Mockito matches them by value, and `eq()` cannot
    // be used here at all: it returns null, which Kotlin's non-null String parameter rejects outright.
    private fun stubOrg(org: String) {
        `when`(settings.getString(DeliverySettingKeys.GITHUB_ORG, "")).thenReturn(org)
    }

    private fun stubBot(login: String) {
        `when`(settings.getString(DeliverySettingKeys.BOT_GITHUB_LOGIN, "")).thenReturn(login)
    }

    private fun stubRepos(repos: List<String>) {
        `when`(settings.getList(DeliverySettingKeys.TARGET_REPOS, emptyList())).thenReturn(repos)
    }

    private companion object {
        fun member(login: String) = GitHubMember(login = login, id = null, avatarUrl = null)
    }
}
