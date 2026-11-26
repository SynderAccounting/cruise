package com.synder.cruise.delivery.engine

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.shared.jpa.BaseEntity
import com.synder.cruise.tenancy.SeedTenancy
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TestTenancy
import com.synder.cruise.tenancy.domain.Organization
import com.synder.cruise.tenancy.domain.OrganizationStatus
import com.synder.cruise.tenancy.repository.OrganizationRepository
import java.util.Optional
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock

/**
 * Codex and Gemini by subscription only where the platform allows it: refused at a launch and on a
 * save of `delivery.engine-auth` in an organization that is not allowed, taken in one that is — the seed organization,
 * and never asked of Claude, whose subscription is the organization's own token.
 */
class EngineSubscriptionPolicyTest {
    private val claude = ClaudeEngine({}) { "claude" }
    private val codex = CodexEngine { "codex" }
    private val gemini = GeminiEngine { "gemini" }
    private val acmeId = UUID.randomUUID()
    private val seed = organization(SeedTenancy.ORG_ID, "Seed", engineSubscriptions = true)
    private val acme = organization(acmeId, "Acme", engineSubscriptions = false)
    private var tenant: Tenant? = Tenant(acmeId, UUID.randomUUID(), "acme-web")

    private val organizations: OrganizationRepository =
        mock(OrganizationRepository::class.java) { call ->
            if (call.method.name == "findById") Optional.ofNullable(listOf(seed, acme).find { it.id == call.arguments[0] }) else null
        }
    private val policy = EngineSubscriptionPolicy(organizations, { tenant }, AgentEngineRegistry(listOf(claude, codex, gemini)))

    @Test
    fun `Codex and Gemini by subscription run only where the platform allows them, and Claude's subscription anywhere`() {
        assertThat(policy.refusal(codex, AuthMethod.SUBSCRIPTION, acmeId)).isEqualTo(
            "Codex by subscription runs only in organizations the platform allows — use an OpenAI API key " +
                "(Organization settings → Connections → AI Engine API)",
        )
        assertThat(policy.refusal(gemini, AuthMethod.SUBSCRIPTION, acmeId)).startsWith("Gemini by subscription").contains("a Gemini API key")
        assertThat(policy.refusal(codex, AuthMethod.API_KEY, acmeId)).isNull()
        assertThat(policy.refusal(claude, AuthMethod.SUBSCRIPTION, acmeId)).isNull()
        assertThat(policy.refusal(codex, AuthMethod.SUBSCRIPTION, null)).describedAs("no organization").isNotNull()

        assertThat(policy.refusal(codex, AuthMethod.SUBSCRIPTION, SeedTenancy.ORG_ID)).isNull()
        assertThat(policy.refusal(gemini, AuthMethod.SUBSCRIPTION, SeedTenancy.ORG_ID)).isNull()

        acme.engineSubscriptions = true
        assertThat(policy.refusal(codex, AuthMethod.SUBSCRIPTION, acmeId)).describedAs("a platform admin allowed it").isNull()
    }

    @Test
    fun `a save of engine-auth that names a subscription the organization may not use is refused`() {
        assertThatThrownBy { policy.validate(KEY, """{"anthropic":{"method":"subscription"},"openai":{"method":"subscription"}}""") }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageStartingWith("Codex by subscription runs only in organizations the platform allows")
        assertThatThrownBy { policy.validate(KEY, """{"google":{"method":"Subscription"}}""") }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageStartingWith("Gemini by subscription")

        val keys = """{"anthropic":{"method":"apiKey"},"openai":{"method":"apikey"},"google":{"method":"apikey"}}"""
        assertThat(policy.validate(KEY, keys)).isEqualTo(keys)
        assertThat(policy.validate(KEY, """{"anthropic":{"method":"subscription"}}""")).describedAs("Claude's own token").isNotNull()
        assertThat(policy.validate(KEY, "")).isEmpty()
        assertThat(policy.validate(DeliverySettingKeys.MODELS_BY_PHASE, """{"openai":{"method":"subscription"}}""")).isNotNull()
    }

    @Test
    fun `an organization the platform allows saves a subscription, and so does the platform's own row`() {
        val subscription = """{"openai":{"method":"subscription"},"google":{"method":"subscription"}}"""

        tenant = TestTenancy.SEED
        assertThat(policy.validate(KEY, subscription)).isEqualTo(subscription)

        tenant = null
        assertThat(policy.validate(KEY, subscription)).describedAs("no organization's row: refused at a launch instead").isEqualTo(subscription)
    }

    private fun organization(
        id: UUID,
        name: String,
        engineSubscriptions: Boolean,
    ) = Organization(slug = name.lowercase(), name = name, status = OrganizationStatus.ACTIVE, engineSubscriptions = engineSubscriptions).apply {
        BaseEntity::class.java
            .getDeclaredField("id")
            .apply { isAccessible = true }
            .set(this, id)
    }

    private companion object {
        const val KEY = DeliverySettingKeys.ENGINE_AUTH
    }
}
