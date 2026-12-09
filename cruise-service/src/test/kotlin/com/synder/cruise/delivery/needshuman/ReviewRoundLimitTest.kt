package com.synder.cruise.delivery.needshuman

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.needshuman.domain.NeedsHumanReason
import com.synder.cruise.delivery.needshuman.service.NeedsHumanFlagsService
import com.synder.cruise.delivery.needshuman.service.ReviewRoundLimit
import com.synder.cruise.integration.github.GitHubClient
import com.synder.cruise.shared.jpa.BaseEntity
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mockito
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions

/** A pull request may have the project's rounds, and as many again each time a person let Cruise go on; at the limit it stops. */
class ReviewRoundLimitTest {
    private val settings = Mockito.mock(DeliverySettingsResolver::class.java)
    private val flags = Mockito.mock(NeedsHumanFlagsService::class.java)
    private val gitHub = Mockito.mock(GitHubClient::class.java)
    private val limit = ReviewRoundLimit(settings, flags, gitHub)
    private val task =
        DeliveryTask(issueKey = "ACME-142", summary = "Refund memo").also {
            BaseEntity::class.java
                .getDeclaredField("id")
                .apply { isAccessible = true }
                .set(it, UUID.randomUUID())
        }
    private val detail = "api #7 has had 10 of its 10 review rounds; its new comments wait for a person."

    init {
        Mockito.`when`(settings.getInt(DeliverySettingKeys.REVIEW_ROUNDS_MAX, ReviewRoundLimit.DEFAULT_MAX)).thenReturn(10)
    }

    @Test
    fun `each time a person let Cruise go on past the limit gives the pull request as many rounds again`() {
        Mockito.`when`(flags.roundLimitsPassed(task.id!!, "api", 7)).thenReturn(1)

        assertThat(limit.allowed(task.id!!, "api", 7)).isEqualTo(20)
        assertThat(limit.reached(task, "acme", "api", 7, rounds = 19, allowed = 20)).isFalse()
        verify(flags, never()).raise(task, NeedsHumanReason.REVIEW_ROUND_LIMIT, detail, ReviewRoundLimit.RAISED_BY, "api", 7)
        verifyNoInteractions(gitHub)
    }

    @Test
    fun `at the limit the task stops for a person and the pull request hears why, once`() {
        Mockito
            .`when`(flags.raise(task, NeedsHumanReason.REVIEW_ROUND_LIMIT, detail, ReviewRoundLimit.RAISED_BY, "api", 7))
            .thenReturn(true)
            .thenReturn(false)

        assertThat(limit.reached(task, "acme", "api", 7, rounds = 10, allowed = 10)).isTrue()
        assertThat(limit.reached(task, "acme", "api", 7, rounds = 10, allowed = 10)).isTrue()

        verify(gitHub).commentOnPullRequest("acme", "api", 7, ReviewRoundLimit.notice(10, 10))
    }
}
