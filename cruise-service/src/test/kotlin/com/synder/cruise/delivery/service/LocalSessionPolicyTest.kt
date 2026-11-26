package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.domain.ClaudeCreditPause
import com.synder.cruise.delivery.domain.ClaudePauseKind
import com.synder.cruise.delivery.engine.AgentEngineRegistry
import com.synder.cruise.delivery.engine.AuthMethod
import com.synder.cruise.delivery.engine.ClaudeCredentials
import com.synder.cruise.delivery.engine.ClaudeCreditPauses
import com.synder.cruise.delivery.engine.ClaudeEngine
import com.synder.cruise.delivery.engine.ClaudeSubscriptions
import com.synder.cruise.delivery.engine.CodexEngine
import com.synder.cruise.delivery.engine.EngineChoice
import com.synder.cruise.delivery.engine.EngineSubscriptionPolicy
import com.synder.cruise.delivery.engine.GeminiEngine
import com.synder.cruise.delivery.process.AgentRuns
import com.synder.cruise.shared.jpa.BaseEntity
import com.synder.cruise.tenancy.SeedTenancy
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TestTenancy
import com.synder.cruise.tenancy.domain.Organization
import com.synder.cruise.tenancy.domain.OrganizationStatus
import com.synder.cruise.tenancy.domain.Project
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
import java.time.Instant
import java.util.Optional
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock

/** The local-session gate: who may run work on this server, read fresh at each start. */
class LocalSessionPolicyTest {
    private val seed = organization(SeedTenancy.ORG_ID, "Seed", localSessions = true)
    private val main = project(SeedTenancy.PROJECT_ID, SeedTenancy.ORG_ID, "Main")
    private val acme = organization(UUID.randomUUID(), "Acme", localSessions = false)
    private val web = project(UUID.randomUUID(), acme.id!!, "Web")

    private var tenant: Tenant? = TestTenancy.SEED

    /** The organizations with a Claude subscription: the seed organization's row is set, as on the server. */
    private val subscribed = mutableSetOf(SeedTenancy.ORG_ID)

    private val organizations: OrganizationRepository =
        mock(OrganizationRepository::class.java) { call ->
            if (call.method.name == "findById") Optional.ofNullable(listOf(seed, acme).find { it.id == call.arguments[0] }) else null
        }
    private val projects: ProjectRepository =
        mock(ProjectRepository::class.java) { call ->
            if (call.method.name == "findById") Optional.ofNullable(listOf(main, web).find { it.id == call.arguments[0] }) else null
        }

    /** The organizations whose projects run Claude by an API key, and those of them that have one. */
    private val onKey = mutableSetOf<UUID>()
    private val keyed = mutableSetOf<UUID>()
    private val credentials: ClaudeCredentials =
        mock(ClaudeCredentials::class.java) { call ->
            if (call.method.name == "missing") {
                val orgId = (call.arguments[0] as Tenant).orgId
                when {
                    orgId in onKey -> ClaudeCredentials.API_KEY_REQUIRED.takeUnless { orgId in keyed }
                    else -> ClaudeSubscriptions.REQUIRED.takeUnless { orgId in subscribed }
                }
            } else {
                null
            }
        }
    private var paused: ClaudeCreditPause? = null
    private val pauses: ClaudeCreditPauses =
        mock(ClaudeCreditPauses::class.java) { call -> if (call.method.name == "openFor") paused else null }
    private val policy = LocalSessionPolicy({ tenant }, projects, organizations, credentials, pauses)

    @Test
    fun `the seed project runs everything, Claude included - with its subscription, as any organization`() {
        assertThat(policy.refusal(claude = false)).isNull()
        assertThat(policy.refusal(claude = true)).isNull()
        policy.check(claude = true)

        subscribed -= SeedTenancy.ORG_ID
        assertThat(policy.refusal(claude = true)).isEqualTo(ClaudeSubscriptions.REQUIRED)
        assertThat(policy.refusal(claude = false)).isNull()
    }

    /**
     * While the session sandbox is on and cannot run here, no agent CLI starts — a session, a Chat turn, a
     * summary — and the gate says why; a clone or a refresh runs no agent and goes on.
     */
    @Test
    fun `an agent run is refused while the session sandbox cannot run, a clone is not`() {
        val sandbox = "The session sandbox is on, but it cannot run on this server: bwrap is not installed."
        val runs =
            object : AgentRuns {
                override fun refusal(): String? = sandbox

                override fun sandboxed(): Boolean = true

                override fun open(environment: MutableMap<String, String>) = throw LocalSessionRefused(sandbox)
            }
        val gated = LocalSessionPolicy({ tenant }, projects, organizations, credentials, pauses, runs)

        assertThat(gated.refusal(claude = false)).isNull()
        assertThat(gated.agentRefusal(claude = false)).isEqualTo(sandbox)
        assertThat(gated.agentRefusal(claude = true)).isEqualTo(sandbox)
        assertThat(gated.toolFreeClaudeRefusal()).isEqualTo(sandbox)
        assertThatThrownBy { gated.checkAgent(claude = true) }.isInstanceOf(LocalSessionRefused::class.java).hasMessage(sandbox)
        gated.check(claude = false)

        subscribed -= SeedTenancy.ORG_ID
        assertThat(gated.agentRefusal(claude = true)).describedAs("the project's own reason first").isEqualTo(ClaudeSubscriptions.REQUIRED)
        assertThat(policy.agentRefusal(claude = false)).describedAs("no sandbox switched on").isNull()
    }

    @Test
    fun `an organization without local sessions runs nothing here, and is told where its work goes`() {
        tenant = Tenant(acme.id!!, web.id, "acme-web")

        assertThat(policy.refusal(claude = false))
            .isEqualTo("Sessions of Acme do not run on this server — give the phase to your own agent (Settings → Agents)")
        assertThatThrownBy { policy.check(claude = true) }
            .isInstanceOf(LocalSessionRefused::class.java)
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("Sessions of Acme do not run on this server")
    }

    /**
     * A document's Summary is Claude with no tool over the document's text alone — no sandbox needed — so an
     * organization without local sessions has it, on its own subscription; with none, it is told to set one; a paused one,
     * the pause; an archived project or an organization not active, nothing. Every other run here stays refused.
     */
    @Test
    fun `an organization without local sessions may have a tool-free Claude run on its own subscription, and nothing else`() {
        tenant = Tenant(acme.id!!, web.id, "acme-web")

        assertThat(policy.toolFreeClaudeRefusal()).isEqualTo(ClaudeSubscriptions.REQUIRED)
        assertThatThrownBy { policy.checkToolFreeClaude() }.isInstanceOf(LocalSessionRefused::class.java).hasMessage(ClaudeSubscriptions.REQUIRED)

        subscribed += acme.id!!
        assertThat(policy.toolFreeClaudeRefusal()).isNull()
        policy.checkToolFreeClaude()
        assertThat(policy.refusal(claude = true)).describedAs("a session is still refused").contains("Sessions of Acme do not run on this server")
        assertThat(policy.refusal(claude = false)).contains("Sessions of Acme do not run on this server")

        paused = ClaudeCreditPause(orgId = acme.id!!, tokenFingerprint = "f00d")
        assertThat(policy.toolFreeClaudeRefusal()).startsWith("Claude's usage limit was reached — Web's queue is paused")
        paused = null

        web.archivedAt = Instant.now()
        assertThat(policy.toolFreeClaudeRefusal()).isEqualTo("Web is archived: none of its work runs on this server")
        web.archivedAt = null
        acme.status = OrganizationStatus.SUSPENDED
        assertThat(policy.toolFreeClaudeRefusal()).isEqualTo("Acme is suspended: none of its work runs on this server")
    }

    @Test
    fun `the seed organization's summaries are asked exactly as its Claude runs are`() {
        assertThat(policy.toolFreeClaudeRefusal()).isNull()
        subscribed -= SeedTenancy.ORG_ID
        assertThat(policy.toolFreeClaudeRefusal()).isEqualTo(ClaudeSubscriptions.REQUIRED)
    }

    @Test
    fun `with local sessions, a Claude run still needs the organization's subscription`() {
        acme.localSessions = true
        tenant = Tenant(acme.id!!, web.id, "acme-web")

        assertThat(policy.refusal(claude = false)).isNull()
        assertThat(policy.refusal(claude = true)).isEqualTo(ClaudeSubscriptions.REQUIRED)

        subscribed += acme.id!!
        assertThat(policy.refusal(claude = true)).isNull()
    }

    @Test
    fun `an archived project runs nothing, the seed organization's included`() {
        main.archivedAt = Instant.now()

        assertThat(policy.refusal(claude = false)).isEqualTo("Main is archived: none of its work runs on this server")
    }

    /**
     * Claude API key: a project set to run Claude by an API key needs the key — a subscription does not stand in
     * for it — and a paused key refuses its Claude runs with its own sentence.
     */
    @Test
    fun `a project on the API key needs the key, and a paused key refuses Claude runs with why`() {
        onKey += SeedTenancy.ORG_ID

        assertThat(policy.refusal(claude = true)).describedAs("its subscription is set, not its key").isEqualTo(ClaudeCredentials.API_KEY_REQUIRED)
        assertThat(policy.refusal(claude = false)).isNull()

        keyed += SeedTenancy.ORG_ID
        assertThat(policy.refusal(claude = true)).isNull()

        paused = ClaudeCreditPause(orgId = SeedTenancy.ORG_ID, tokenFingerprint = "beef", kind = ClaudePauseKind.INVALID_KEY)
        assertThat(policy.refusal(claude = true))
            .isEqualTo("Claude's API key was refused as invalid — Main's queue is paused until a manager resumes it or replaces the key")
        paused = ClaudeCreditPause(orgId = SeedTenancy.ORG_ID, tokenFingerprint = "beef", kind = ClaudePauseKind.CREDIT)
        assertThat(policy.refusal(claude = true)).startsWith("Claude's API key ran out of credit — Main's queue is paused")
    }

    /**
     * Codex or Gemini by subscription — a login kept on this server — only in an organization the
     * platform allows; by their API keys, and Claude by its own token, anywhere. With no policy, nothing is refused.
     */
    @Test
    fun `an engine's subscription the organization may not use is refused, and asked of the open organization`() {
        val engines = AgentEngineRegistry(listOf(CodexEngine { "codex" }, GeminiEngine { "gemini" }))
        val subscriptions = EngineSubscriptionPolicy(organizations, { tenant }, engines)
        val gated = LocalSessionPolicy({ tenant }, projects, organizations, credentials, pauses, engineSubscriptions = subscriptions)
        val codex = EngineChoice(CodexEngine { "codex" }, null, AuthMethod.SUBSCRIPTION)

        tenant = Tenant(acme.id!!, web.id, "web")
        assertThat(gated.engineRefusal(codex)).startsWith("Codex by subscription runs only in organizations the platform allows")
        assertThat(gated.engineRefusal(codex.copy(authMethod = AuthMethod.API_KEY))).isNull()
        assertThat(gated.engineRefusal(EngineChoice(ClaudeEngine({}) { "claude" }, null, AuthMethod.SUBSCRIPTION))).isNull()
        assertThat(policy.engineRefusal(codex)).describedAs("no policy").isNull()

        tenant = TestTenancy.SEED
        seed.engineSubscriptions = true
        assertThat(gated.engineRefusal(codex)).isNull()
    }

    /** A Claude subscription whose credit ran out starts no Claude run until it is resumed — and only Claude. */
    @Test
    fun `a paused Claude subscription refuses Claude runs with the pause's sentence, and nothing else`() {
        paused = ClaudeCreditPause(orgId = SeedTenancy.ORG_ID, tokenFingerprint = "f00d")

        assertThat(policy.refusal(claude = true)).isEqualTo(
            "Claude's usage limit was reached — Main's queue is paused until a manager resumes it or replaces the token",
        )
        assertThat(policy.refusal(claude = false)).isNull()
        assertThatThrownBy { policy.check(claude = true) }.isInstanceOf(LocalSessionRefused::class.java)

        // Auto-resume: a pause that ends by itself says when.
        paused = ClaudeCreditPause(orgId = SeedTenancy.ORG_ID, tokenFingerprint = "f00d", resumeAt = Instant.parse("2099-10-26T14:02:00Z"))
        assertThat(policy.refusal(claude = true)).isEqualTo(
            "Claude's usage limit was reached — Main's queue is paused; it resumes by itself at Oct 26, 14:02 UTC, " +
                "or a manager can resume it now",
        )

        paused = null
        assertThat(policy.refusal(claude = true)).isNull()
    }

    @Test
    fun `an organization that is not active runs nothing`() {
        acme.localSessions = true
        acme.status = OrganizationStatus.SUSPENDED
        tenant = Tenant(acme.id!!, web.id, "acme-web")

        assertThat(policy.refusal(claude = false)).isEqualTo("Acme is suspended: none of its work runs on this server")
    }

    @Test
    fun `no project open is no work on this server`() {
        for (none in listOf(null, Tenant.PLATFORM, Tenant(acme.id!!, null))) {
            tenant = none
            assertThat(policy.refusal(claude = false)).describedAs("$none").isEqualTo("No project is open: work on this server belongs to a project")
        }
    }

    private fun organization(
        id: UUID,
        name: String,
        localSessions: Boolean,
    ) = Organization(slug = name.lowercase(), name = name, status = OrganizationStatus.ACTIVE, localSessions = localSessions).withId(id)

    private fun project(
        id: UUID,
        orgId: UUID,
        name: String,
    ) = Project(orgId = orgId, key = name.lowercase(), name = name, storageKey = if (orgId == SeedTenancy.ORG_ID) "" else name.lowercase())
        .withId(id)

    private fun <T : BaseEntity> T.withId(id: UUID): T =
        apply {
            BaseEntity::class.java
                .getDeclaredField("id")
                .apply { isAccessible = true }
                .set(this, id)
        }
}
