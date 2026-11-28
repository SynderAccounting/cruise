package com.synder.cruise.delivery.engine

import com.synder.cruise.delivery.config.DeliverySettingKeys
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

/**
 * Which credential a project's Claude runs use: the method `delivery.engine-auth` → `anthropic`
 * names as the project reads it — the subscription when nothing names one — and that method's credential: the subscription's
 * token, or the API key, the project's own row else its organization's, never a platform row.
 */
class ClaudeCredentialsTest {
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
    private val credentials = ClaudeCredentials(repository, settingsService, ClaudeSubscriptions(repository, settingsService))

    /** The seed organization names no method for Claude anywhere: its runs keep the subscription. */
    @Test
    fun `with no method named anywhere, the subscription is the credential, the seed organization's included`() {
        rows += row(TOKEN, "seed-org-token", SeedTenancy.ORG_ID, null)
        rows += row(API_KEY, "sk-ant-api03-seed-org-key", SeedTenancy.ORG_ID, null)
        rows += row(AUTH, "{}", null, null)

        assertThat(credentials.methodFor(seed)).isEqualTo(AuthMethod.SUBSCRIPTION)
        val used = credentials.inUse(seed)!!
        assertThat(used.method).isEqualTo(AuthMethod.SUBSCRIPTION)
        assertThat(used.secret).isEqualTo("seed-org-token")
        assertThat(used.variable).isEqualTo(IntegrationKeys.CLAUDE_CODE_OAUTH_TOKEN)
        assertThat(credentials.missing(seed)).isNull()
    }

    @Test
    fun `the organization's default names the API key for its projects, and a project's own row wins over it`() {
        rows += row(TOKEN, "org-token", acme, null)
        rows += row(API_KEY, "sk-ant-api03-org-key", acme, null)
        rows += row(AUTH, """{"anthropic":{"method":"apikey"},"openai":{"method":"apikey"}}""", acme, null)
        rows += row(AUTH, """{"anthropic":{"method":"subscription"}}""", acme, api.projectId)

        val web = credentials.inUse(web)!!
        assertThat(web.method).isEqualTo(AuthMethod.API_KEY)
        assertThat(web.secret).isEqualTo("sk-ant-api03-org-key")
        assertThat(web.variable).isEqualTo(IntegrationKeys.ANTHROPIC_API_KEY)
        assertThat(web.source).isEqualTo(ClaudeSubscription.Source.ORG)
        assertThat(web.owner).isNull()
        assertThat(credentials.inUse(api)!!.secret).isEqualTo("org-token")
    }

    @Test
    fun `a project's own key overrides its organization's, and a platform row or a blank one is nobody's key`() {
        rows += row(AUTH, """{"anthropic":{"method":"apiKey"}}""", acme, null)
        rows += row(API_KEY, "sk-ant-api03-server-row", null, null)
        rows += row(API_KEY, " ", acme, null)

        assertThat(credentials.inUse(web)).isNull()
        assertThat(credentials.missing(web)).isEqualTo(ClaudeCredentials.API_KEY_REQUIRED)

        rows += row(API_KEY, "sk-ant-api03-web-own-9a1b", acme, web.projectId)
        val own = credentials.inUse(web)!!
        assertThat(own.source).isEqualTo(ClaudeSubscription.Source.PROJECT)
        assertThat(own.last4).isEqualTo("9a1b")
        assertThat(credentials.missing(web)).isNull()
        assertThat(credentials.missing(api)).describedAs("the other project has no key of its own").isEqualTo(ClaudeCredentials.API_KEY_REQUIRED)
    }

    /** A blank row is no credential: a project's blank key or token leaves it its organization's, never none. */
    @Test
    fun `a project's blank row hides neither its organization's key nor its token`() {
        rows += row(AUTH, """{"anthropic":{"method":"apiKey"}}""", acme, null)
        rows += row(API_KEY, "sk-ant-api03-org-key", acme, null)
        rows += row(API_KEY, "  ", acme, web.projectId)
        rows += row(TOKEN, "org-token", acme, null)
        rows += row(TOKEN, "", acme, web.projectId)

        val key = credentials.inUse(web)!!
        assertThat(key.secret).isEqualTo("sk-ant-api03-org-key")
        assertThat(key.source).isEqualTo(ClaudeSubscription.Source.ORG)
        assertThat(credentials.of(web, AuthMethod.SUBSCRIPTION)!!.secret).isEqualTo("org-token")
    }

    @Test
    fun `a project on the subscription with none is missing the subscription, whatever key it has`() {
        rows += row(API_KEY, "sk-ant-api03-org-key", acme, null)

        assertThat(credentials.inUse(web)).isNull()
        assertThat(credentials.missing(web)).isEqualTo(ClaudeSubscriptions.REQUIRED)
        assertThat(credentials.of(web, AuthMethod.API_KEY)!!.secret).isEqualTo("sk-ant-api03-org-key")
    }

    @Test
    fun `a key and a token are told apart by their fingerprints, and nothing prints either`() {
        val key = ClaudeCredential(AuthMethod.API_KEY, "sk-ant-api03-first-key-77aa", ClaudeSubscription.Source.ORG, null)

        assertThat(key.fingerprint).hasSize(16).isEqualTo(ClaudeSubscription.fingerprintOf(key.secret))
        assertThat(key.fingerprint).isNotEqualTo(ClaudeSubscription.fingerprintOf("sk-ant-oat01-a-token"))
        assertThat(key.toString()).doesNotContain(key.secret).contains("…77aa")
    }

    private fun row(
        key: String,
        value: String,
        orgId: UUID?,
        projectId: UUID?,
    ) = SettingsEntry(
        key,
        value,
        if (key == AUTH) SettingsCategory.DELIVERY_SETTING else SettingsCategory.INTEGRATION_TOKEN,
        orgId = orgId,
        projectId = projectId,
    )

    private companion object {
        const val TOKEN = IntegrationKeys.CLAUDE_CODE_OAUTH_TOKEN
        const val API_KEY = IntegrationKeys.ANTHROPIC_API_KEY
        const val AUTH = DeliverySettingKeys.ENGINE_AUTH
    }
}
