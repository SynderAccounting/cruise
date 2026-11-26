package com.synder.cruise.delivery.config

import java.io.File
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

/**
 * `delivery.github-org` has no fallback: set, it is the organization's value; missing or blank, work that needs
 * it stops with the sentence that says where to set it — and no GitHub address in the code has an organization written in.
 */
class GitHubOrgNameTest {
    private val settings = mock(DeliverySettingsResolver::class.java)

    @Test
    fun `a set GitHub organization is the organization's value, the seed organization's included`() {
        `when`(settings.getString(DeliverySettingKeys.GITHUB_ORG, "")).thenReturn("acme-org")

        assertThat(GitHubOrgName.require(settings)).isEqualTo("acme-org")
        assertThat(GitHubOrgName.of(settings)).isEqualTo("acme-org")
    }

    @Test
    fun `a missing or blank GitHub organization is not set, and work that needs it is told where to set it`() {
        for (stored in listOf("", "   ", null)) {
            `when`(settings.getString(DeliverySettingKeys.GITHUB_ORG, "")).thenReturn(stored)

            assertThat(GitHubOrgName.of(settings)).describedAs("[$stored]").isNull()
            assertThatThrownBy { GitHubOrgName.require(settings) }
                .describedAs("[$stored]")
                .isInstanceOf(IllegalStateException::class.java)
                .hasMessage("Set the GitHub organization in Organization settings → Connections → GitHub")
        }
    }

    @Test
    fun `a GitHub organization saved with spaces around it is read without them`() {
        `when`(settings.getString(DeliverySettingKeys.GITHUB_ORG, "")).thenReturn(" acme ")

        assertThat(GitHubOrgName.require(settings)).isEqualTo("acme")
    }

    /**
     * No fallback can come back as an address: wherever the code writes a GitHub address, the organization is a value
     * it was given (`github.com/$org/…`) or a placeholder (`github.com/<org>/…`), never a name. Found by the address's
     * shape, so no organization has to be spelled here to be refused.
     */
    @Test
    fun `no source file writes a GitHub address with an organization's name in it`() {
        val sources = File("src/main/kotlin")
        assertThat(sources).isDirectory()
        val namedOrganization = Regex("""github\.com/(?![$<{])[A-Za-z0-9][A-Za-z0-9-]*/""", RegexOption.IGNORE_CASE)

        val naming =
            sources
                .walkTopDown()
                .filter { it.isFile && it.extension == "kt" }
                .flatMap { file -> namedOrganization.findAll(file.readText()).map { "${file.relativeTo(sources).path}: ${it.value}" } }
                .toList()

        assertThat(naming).isEmpty()
    }

    /**
     * The one place it is read: every other reader would be a second fallback a blank or missing row could
     * disagree with. [DeliverySettingKeys.GITHUB_ORG] is the raw key, so only the setting's own plumbing — the key's
     * declaration, its scope, its catalog entry, the new-organization template that keeps it out of what a new
     * organization starts with (it reads no value), the platform admin page that says whether GitHub is set for an
     * organization (a row's presence, never its value), the catalog of integrations that names it among GitHub's keys (it
     * reads no value), and [GitHubOrgName] itself — may name it; everything that wants the
     * organization goes through [GitHubOrgName.of] or [GitHubOrgName.require] instead.
     */
    @Test
    fun `DeliverySettingKeys-GITHUB_ORG is referenced only by the setting's own plumbing`() {
        val sources = File("src/main/kotlin")
        assertThat(sources).isDirectory()
        val allowed =
            setOf(
                "com/synder/cruise/delivery/config/GitHubOrgName.kt",
                "com/synder/cruise/delivery/config/DeliverySettingKeys.kt",
                "com/synder/cruise/settings/domain/SettingScopes.kt",
                "com/synder/cruise/settings/domain/SettingsCatalog.kt",
                "com/synder/cruise/security/service/NewOrganizationTemplate.kt",
                "com/synder/cruise/security/service/AdminOrganizationDetailsService.kt",
                "com/synder/cruise/integration/Integration.kt",
            )

        val referencing =
            sources
                .walkTopDown()
                .filter { it.isFile && it.extension == "kt" }
                .filter { "GITHUB_ORG" in it.readText() }
                .map { it.relativeTo(sources).path }
                .toList()

        assertThat(referencing).containsExactlyInAnyOrderElementsOf(allowed)
    }
}
