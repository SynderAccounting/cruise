package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.integration.github.GitHubActivity
import com.synder.cruise.integration.github.GitHubClient
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mockito

/** Review activity is a person's: not a review bot, not Cruise, not the pull request's author, not a reply Cruise marked. */
class PersonReviewActivityTest {
    private val gitHub = Mockito.mock(GitHubClient::class.java)
    private val settings =
        Mockito.mock(DeliverySettingsResolver::class.java).also {
            Mockito.`when`(it.botLogins()).thenReturn(setOf("coderabbitai", "@copilot-pull-request-reviewer"))
            Mockito.`when`(it.getString(DeliverySettingKeys.BOT_GITHUB_LOGIN, "")).thenReturn("cruise-bot")
        }
    private val activity = PersonReviewActivity(gitHub, settings)

    private fun seen(vararg found: GitHubActivity): Boolean {
        Mockito.`when`(gitHub.reviewActivity("acme", "core", 7)).thenReturn(found.toList())
        return activity.seen("acme", "core", 7, author = "dev-kate")
    }

    @Test
    fun `bots, Cruise, the pull request's author and Cruise's marked replies are nobody looking`() {
        assertThat(
            seen(
                GitHubActivity("coderabbitai[bot]", false, "Nit: naming"),
                GitHubActivity("Copilot-Pull-Request-Reviewer[bot]", false, "Consider a guard"),
                GitHubActivity("some-app[bot]", true, "Coverage 91%"),
                GitHubActivity("cruise-bot", false, "Fixed in abc123"),
                GitHubActivity("dev-kate", false, "Self-note"),
                GitHubActivity("dev-max", false, "Fixed in abc123\n${PortalReplies.MARKER}"),
            ),
        ).isFalse()
    }

    @Test
    fun `a person's review or comment is`() {
        assertThat(seen(GitHubActivity("coderabbitai[bot]", true, "Nit"), GitHubActivity("lead-ann", false, "Why a new client?"))).isTrue()
    }
}
