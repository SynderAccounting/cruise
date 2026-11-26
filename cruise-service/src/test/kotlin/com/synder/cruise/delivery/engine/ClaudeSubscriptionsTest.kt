package com.synder.cruise.delivery.engine

import com.synder.cruise.integration.IntegrationKeys
import com.synder.cruise.settings.domain.SettingsCategory
import com.synder.cruise.settings.domain.SettingsEntry
import com.synder.cruise.settings.repository.SettingsRepository
import com.synder.cruise.settings.service.SettingsService
import com.synder.cruise.tenancy.SeedTenancy
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TestTenancy
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

/** Which subscription a project's Claude runs use: its own row, else its organization's — the seed organization's too. */
class ClaudeSubscriptionsTest {
    private val acme = UUID.randomUUID()
    private val web = Tenant(acme, UUID.randomUUID(), "acme-web")
    private val api = Tenant(acme, UUID.randomUUID(), "acme-api")
    private val seed = TestTenancy.SEED

    private val rows = mutableListOf<SettingsEntry>()
    private val repository: SettingsRepository =
        mock(SettingsRepository::class.java).also { repository ->
            `when`(repository.findAllByKey(ArgumentMatchers.anyString())).thenAnswer { ask -> rows.filter { it.key == ask.getArgument(0) } }
        }
    private val settingsService: SettingsService =
        mock(SettingsService::class.java).also { settings ->
            val any = ArgumentMatchers.any(SettingsEntry::class.java) ?: row(TOKEN, "", null, null)
            `when`(settings.decrypted(any)).thenAnswer { (it.getArgument(0) as SettingsEntry).value }
        }
    private val subscriptions = ClaudeSubscriptions(repository, settingsService)

    @Test
    fun `a project's own row wins over its organization's, which its other projects use`() {
        rows += row(TOKEN, "org-token", acme, null)
        rows += row(TOKEN, "web-token", acme, web.projectId)

        val own = subscriptions.resolve(web)!!
        val inherited = subscriptions.resolve(api)!!

        assertThat(own.token).isEqualTo("web-token")
        assertThat(own.source).isEqualTo(ClaudeSubscription.Source.PROJECT)
        assertThat(inherited.token).isEqualTo("org-token")
        assertThat(inherited.source).isEqualTo(ClaudeSubscription.Source.ORG)
    }

    /** A blank row is no token: a project's blank row leaves it its organization's subscription. */
    @Test
    fun `a project's blank row hides not its organization's token`() {
        rows += row(TOKEN, "org-token", acme, null)
        rows += row(TOKEN, " ", acme, web.projectId)

        val inherited = subscriptions.resolve(web)!!

        assertThat(inherited.token).isEqualTo("org-token")
        assertThat(inherited.source).isEqualTo(ClaudeSubscription.Source.ORG)
    }

    @Test
    fun `the owner is read beside the token`() {
        rows += row(TOKEN, "org-token", acme, null)
        rows += row(OWNER, "Alex Morgan", acme, null)

        assertThat(subscriptions.resolve(web)!!.owner).isEqualTo("Alex Morgan")
    }

    /** No server token stands in for a missing row, the seed organization's included: its runs need its row as any organization's do. */
    @Test
    fun `the seed organization has a subscription only with its row`() {
        assertThat(subscriptions.resolve(seed)).isNull()

        rows += row(TOKEN, "seed-org-token", SeedTenancy.ORG_ID, null)
        assertThat(subscriptions.resolve(seed)!!.token).isEqualTo("seed-org-token")
        assertThat(subscriptions.resolve(seed)!!.source).isEqualTo(ClaudeSubscription.Source.ORG)
    }

    @Test
    fun `a platform row or an empty one is nobody's subscription`() {
        rows += row(TOKEN, "server-row", null, null)
        rows += row(TOKEN, " ", acme, null)

        assertThat(subscriptions.resolve(web)).isNull()
    }

    @Test
    fun `an organization may run Claude only with a subscription, the seed organization too`() {
        assertThat(subscriptions.available(seed)).isFalse()
        assertThat(subscriptions.available(web)).isFalse()

        rows += row(TOKEN, "org-token", acme, null)
        rows += row(TOKEN, "seed-org-token", SeedTenancy.ORG_ID, null)
        assertThat(subscriptions.available(web)).isTrue()
        assertThat(subscriptions.available(seed)).isTrue()
    }

    @Test
    fun `the fingerprint is stable for one token and differs for another, and nothing prints the token`() {
        val one = ClaudeSubscription("sk-ant-oat01-first-token-4f2c", ClaudeSubscription.Source.ORG, owner = null)

        assertThat(one.fingerprint).hasSize(16).isEqualTo(ClaudeSubscription(one.token, ClaudeSubscription.Source.PROJECT, "x").fingerprint)
        assertThat(one.fingerprint).isNotEqualTo(ClaudeSubscription("sk-ant-oat01-other-token", ClaudeSubscription.Source.ORG, null).fingerprint)
        assertThat(one.last4).isEqualTo("4f2c")
        assertThat(one.toString()).doesNotContain(one.token).contains("…4f2c")
    }

    private fun row(
        key: String,
        value: String,
        orgId: UUID?,
        projectId: UUID?,
    ) = SettingsEntry(key, value, SettingsCategory.INTEGRATION_TOKEN, orgId = orgId, projectId = projectId)

    private companion object {
        const val TOKEN = IntegrationKeys.CLAUDE_CODE_OAUTH_TOKEN
        const val OWNER = IntegrationKeys.CLAUDE_SUBSCRIPTION_OWNER
    }
}
