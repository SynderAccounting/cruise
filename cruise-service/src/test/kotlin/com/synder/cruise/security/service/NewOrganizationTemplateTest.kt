package com.synder.cruise.security.service

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ObjectNode
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.engine.AgentEngineRegistry
import com.synder.cruise.delivery.engine.ClaudeEngine
import com.synder.cruise.delivery.engine.CodexEngine
import com.synder.cruise.delivery.engine.EngineSubscriptionPolicy
import com.synder.cruise.delivery.engine.GeminiEngine
import com.synder.cruise.integration.IntegrationKeys
import com.synder.cruise.integration.OutboundAddressPolicy
import com.synder.cruise.integration.OutboundAddressSettings
import com.synder.cruise.settings.BaselineReferenceData
import com.synder.cruise.settings.domain.PlatformSettingKeys
import com.synder.cruise.settings.domain.SettingsCategory
import com.synder.cruise.settings.domain.SettingsEntry
import com.synder.cruise.settings.repository.SettingsRepository
import com.synder.cruise.settings.service.SettingValidator
import com.synder.cruise.settings.service.SettingsLookup
import com.synder.cruise.sources.ExampleSources
import com.synder.cruise.sources.SourceSettingKeys
import com.synder.cruise.sources.canonicalSourceSettings
import com.synder.cruise.tenancy.TenantSource
import com.synder.cruise.tenancy.TestTenancy
import com.synder.cruise.tenancy.domain.Organization
import com.synder.cruise.tenancy.domain.OrganizationStatus
import com.synder.cruise.tenancy.repository.OrganizationRepository
import java.net.InetAddress
import java.util.Optional
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.springframework.beans.factory.support.StaticListableBeanFactory

/**
 * The new-organization template: what a new installation starts with — neutral values — and what a
 * save of it is refused for, so a broken template never meets a new organization.
 */
class NewOrganizationTemplateTest {
    private val mapper = ObjectMapper()
    private val key = PlatformSettingKeys.NEW_ORGANIZATION_SETTINGS

    /** The template the baseline's own file seeds: three connectors and three project settings. */
    private val seededTemplate: String by lazy { BaselineReferenceData.value(key) }

    /** Its three connectors alone: the least a template may hold. */
    private val seeded: String by lazy {
        (mapper.readTree(seededTemplate) as ObjectNode).retain(SourceSettingKeys.JIRA, SourceSettingKeys.GIT, SourceSettingKeys.FIGMA).toString()
    }

    /** A template over a stored value of [stored] (none for null), saved by the seed organization — which the https rule exempts. */
    private fun template(stored: String? = null): NewOrganizationTemplate {
        val repository =
            mock(SettingsRepository::class.java) { invocation ->
                if (invocation.method.name != "findAllByKey") return@mock null
                listOfNotNull(
                    stored
                        ?.takeIf {
                            invocation.getArgument<String>(0) == key
                        }?.let { SettingsEntry(key = key, value = it, category = SettingsCategory.DELIVERY_SETTING) },
                )
            }
        val tenants = TenantSource { TestTenancy.SEED }
        val addresses =
            OutboundAddressSettings(
                OutboundAddressPolicy(
                    tenants,
                    mock(OrganizationRepository::class.java),
                    { listOf(InetAddress.getByName("93.184.216.34")) },
                    emptyList(),
                ),
            )
        val beans = StaticListableBeanFactory()
        val template =
            NewOrganizationTemplate(
                DeliverySettingsResolver(SettingsLookup(repository, tenants)),
                beans.getBeanProvider(SettingValidator::class.java),
                addresses,
            )
        beans.addBean("sources", canonicalSourceSettings())
        beans.addBean("addresses", addresses)
        // The open organization — the seed organization here — is allowed Codex and Gemini by subscription: the template is not.
        val allowed = Organization(slug = "acme", name = "Acme", status = OrganizationStatus.ACTIVE, engineSubscriptions = true)
        val organizations =
            mock(OrganizationRepository::class.java) { call -> if (call.method.name == "findById") Optional.of(allowed) else null }
        val engines = AgentEngineRegistry(listOf(ClaudeEngine({}) { "claude" }, CodexEngine { "codex" }, GeminiEngine { "gemini" }))
        beans.addBean("engineSubscriptions", EngineSubscriptionPolicy(organizations, tenants, engines))
        beans.addBean("template", template)
        return template
    }

    private fun seededTree(): ObjectNode = mapper.readTree(seeded) as ObjectNode

    private fun refusal(value: String): String {
        val error = runCatching { template().validate(key, value) }.exceptionOrNull()
        assertThat(error).`as`(value).isInstanceOf(IllegalArgumentException::class.java)
        return error!!.message.orEmpty()
    }

    @Test
    fun `the seeded template is accepted as it is, and holds the three connectors a new organization cannot do without`() {
        assertThat(template().validate(key, seeded)).isEqualTo(seeded)
        assertThat(
            seededTree().fieldNames().asSequence().toList(),
        ).containsExactly(SourceSettingKeys.JIRA, SourceSettingKeys.GIT, SourceSettingKeys.FIGMA)
        assertThat(NewOrganizationTemplate.REQUIRED).containsExactlyInAnyOrder(SourceSettingKeys.JIRA, SourceSettingKeys.GIT, SourceSettingKeys.FIGMA)
    }

    @Test
    fun `the seeded Jira connector names no custom field, and reads as much as the seed organization's`() {
        val jira = seededTree()[SourceSettingKeys.JIRA] as ObjectNode
        val seeded = mapper.readTree(ExampleSources.values.getValue(SourceSettingKeys.JIRA)) as ObjectNode

        assertThat(jira["fields"].properties().map { it.value.asText() }).hasSize(8).allMatch { it.isEmpty() }
        assertThat(jira["fields"].fieldNames().asSequence().toList()).isEqualTo(seeded["fields"].fieldNames().asSequence().toList())
        for (part in listOf("comments", "images", "retry")) assertThat(jira[part]).describedAs(part).isEqualTo(seeded[part])
    }

    @Test
    fun `the seeded GitHub connector is GitHub's public API, cloned over https by the portal and its agents alike`() {
        val git = seededTree()[SourceSettingKeys.GIT] as ObjectNode
        val seeded = mapper.readTree(ExampleSources.values.getValue(SourceSettingKeys.GIT)) as ObjectNode

        for (part in listOf("apiUrl", "graphqlUrl", "cloneUrl", "retry")) assertThat(git[part]).describedAs(part).isEqualTo(seeded[part])
        assertThat(git["agentCloneUrl"].asText()).isEqualTo("https://github.com/{org}/{repo}.git")
    }

    @Test
    fun `the seeded Figma connector is the seed organization's`() {
        assertThat(seededTree()[SourceSettingKeys.FIGMA]).isEqualTo(mapper.readTree(ExampleSources.values.getValue(SourceSettingKeys.FIGMA)))
    }

    @Test
    fun `a template without a connector the portal cannot do without is refused, naming it`() {
        val noGit = seededTree().apply { remove(SourceSettingKeys.GIT) }

        assertThat(refusal(noGit.toString())).contains("sources.git is missing")
    }

    @Test
    fun `a connector the portal cannot do without given as null is missing, not to be left out`() {
        val nullGit = seededTree().apply { putNull(SourceSettingKeys.GIT) }

        assertThat(refusal(nullGit.toString()))
            .contains("sources.git is missing: a new organization cannot do without it")
            .doesNotContain("leave it out")
            .containsOnlyOnce("sources.git")
    }

    @Test
    fun `QA's settings, and the settings that say who an organization is, are each organization's own`() {
        val tree =
            seededTree().apply {
                put(IntegrationKeys.TEST_SERVER_BASE_URL, "https://qa.acme.example")
                put(IntegrationKeys.TEST_SERVER_EMAIL, "qa@acme.example")
                put(DeliverySettingKeys.GITHUB_ORG, "acme-org")
                put(DeliverySettingKeys.BOT_GITHUB_LOGIN, "acme-bot")
                put(IntegrationKeys.CLAUDE_SUBSCRIPTION_OWNER, "Kate Lee")
                put(DeliverySettingKeys.QA_HANDOVER_ENABLED, "true")
                put(DeliverySettingKeys.QA_AGENT_RESOLUTION_MODE, "AUTO")
                put(DeliverySettingKeys.JIRA_PROJECT_KEY, "SD")
                put(DeliverySettingKeys.TARGET_REPOS, """["core"]""")
                put(DeliverySettingKeys.PRIMARY_REPO, "core")
                put(DeliverySettingKeys.REPO_REVIEWERS, """{"core":["alice"]}""")
                put(DeliverySettingKeys.REVIEWERS_FRONTEND, "bob")
                put(DeliverySettingKeys.REVIEWERS_BOTS, "review-bot-two")
            }

        assertThat(refusal(tree.toString()))
            .contains("${IntegrationKeys.TEST_SERVER_BASE_URL} is a QA setting: a new organization has no QA")
            .contains("${IntegrationKeys.TEST_SERVER_EMAIL} is a QA setting")
            .contains("${DeliverySettingKeys.QA_HANDOVER_ENABLED} is a QA setting")
            .contains("${DeliverySettingKeys.QA_AGENT_RESOLUTION_MODE} is a QA setting")
            .contains("${DeliverySettingKeys.GITHUB_ORG} is the organization's own GitHub organization: each organization sets its own")
            .contains("${DeliverySettingKeys.BOT_GITHUB_LOGIN} is the GitHub login of the organization's own bot: each organization sets its own")
            .contains("${IntegrationKeys.CLAUDE_SUBSCRIPTION_OWNER} names the person whose Claude subscription")
            .contains(
                "${DeliverySettingKeys.JIRA_PROJECT_KEY} is the Jira project a project of the organization works on: each organization sets its own",
            ).contains("${DeliverySettingKeys.TARGET_REPOS} names the repositories")
            .contains("${DeliverySettingKeys.PRIMARY_REPO} names the repository")
            .contains("${DeliverySettingKeys.REPO_REVIEWERS} names the organization's own reviewers on GitHub")
            .contains("${DeliverySettingKeys.REVIEWERS_FRONTEND} names the organization's own reviewers on GitHub")
            .contains("${DeliverySettingKeys.REVIEWERS_BOTS} names the organization's own bots on GitHub")
    }

    @Test
    fun `only an organization's or a project's settings that are not secrets may be in it - never the server's`() {
        val tree =
            seededTree().apply {
                put("GITHUB_TOKEN", "ghp_x")
                put("delivery.base-branch", "main")
                put(PlatformSettingKeys.SIGNUP_MODE, "OPEN")
                put(DeliverySettingKeys.MAX_CONCURRENT_SESSIONS, "4")
                put("delivery.no-such-key", "x")
                put(DeliverySettingKeys.JIRA_SYNC_ENABLED, "true")
                put(SourceSettingKeys.PHASES, """{"read":"all","waitSeconds":300}""")
            }

        assertThat(refusal(tree.toString()))
            .contains("GITHUB_TOKEN is a secret")
            .contains("${DeliverySettingKeys.JIRA_SYNC_ENABLED} is given to each project as it is made: an organization's value would never apply")
            .contains("${SourceSettingKeys.PHASES} is given to each project as it is made")
            .contains("${PlatformSettingKeys.SIGNUP_MODE} is the server's own setting, not an organization's or a project's")
            .contains("${DeliverySettingKeys.MAX_CONCURRENT_SESSIONS} is the server's own setting")
            .contains("delivery.no-such-key is not a setting")
            .doesNotContain("delivery.base-branch")
    }

    /**
     * A project's setting may be in it too — the organization's row of it is what each of its projects
     * follows. The seeded template is taken as it is, and a new organization gets the three as their own
     * saves store them.
     */
    @Test
    fun `a project's settings may be in it, and the seeded template is accepted as it is`() {
        assertThat(template().validate(key, seededTemplate)).isEqualTo(seededTemplate)

        val rows = template(seededTemplate).rows()

        assertThat(rows.keys).containsExactly(
            SourceSettingKeys.JIRA,
            SourceSettingKeys.GIT,
            SourceSettingKeys.FIGMA,
            DeliverySettingKeys.MODELS_BY_PHASE,
            DeliverySettingKeys.ENGINE_AUTH,
            DeliverySettingKeys.MAX_TURNS_PER_PHASE,
        )
        assertThat(rows.getValue(DeliverySettingKeys.MODELS_BY_PHASE)).isEqualTo(
            """{"Default":{"provider":"anthropic","model":"sonnet"},"RESEARCH":{"provider":"anthropic","model":"sonnet"},""" +
                """"DESIGN":{"provider":"anthropic","model":"sonnet"},"PLAN":{"provider":"anthropic","model":"opus"},""" +
                """"IMPLEMENT":{"provider":"anthropic","model":"opus"},"REVIEW":{"provider":"anthropic","model":"sonnet"},""" +
                """"BugFix":{"provider":"anthropic","model":"sonnet"}}""",
        )
        assertThat(rows.getValue(DeliverySettingKeys.ENGINE_AUTH)).isEqualTo(
            """{"anthropic":{"method":"apikey"},"openai":{"method":"apikey"},"google":{"method":"apikey"}}""",
        )
        assertThat(rows.getValue(DeliverySettingKeys.MAX_TURNS_PER_PHASE)).isEqualTo("200")

        val more = seededTree().apply { put("delivery.base-branch", "main") }
        assertThat(mapper.readTree(template().validate(key, more.toString()))["delivery.base-branch"].asText()).isEqualTo("main")
    }

    /**
     * Every new organization starts not allowed Codex and Gemini by subscription, so the template may
     * not give it one — whatever the organization that checks it may run.
     */
    @Test
    fun `the template may not give a new organization Codex or Gemini by subscription`() {
        val subscription =
            seededTree().apply {
                set<ObjectNode>(DeliverySettingKeys.ENGINE_AUTH, mapper.readTree("""{"openai":{"method":"subscription"}}"""))
            }

        assertThat(refusal(subscription.toString()))
            .contains(DeliverySettingKeys.ENGINE_AUTH)
            .contains("Codex by subscription runs only in organizations the platform allows")
        assertThat(template().validate(key, seededTemplate)).describedAs("API keys, Claude's among them").isEqualTo(seededTemplate)
    }

    @Test
    fun `each value is checked as its own save checks it, and every problem is named in one refusal`() {
        val tree = seededTree()
        (tree[SourceSettingKeys.FIGMA]["render"] as ObjectNode).put("nodesPerCall", 500)
        tree.put("JIRA_EMAIL", "  ")

        assertThat(refusal(tree.toString()))
            .contains("sources.figma: render.nodesPerCall must be a whole number from 1 to 50")
            .doesNotContain("sources.figma: sources.figma")
            .contains("JIRA_EMAIL is empty")
    }

    @Test
    fun `an address that is not https is refused, though the seed organization itself may save one`() {
        val tree = seededTree()
        (tree[SourceSettingKeys.GIT] as ObjectNode).put("apiUrl", "http://github.example")
        tree.put("JIRA_URL", "http://acme.atlassian.net")

        assertThat(refusal(tree.toString()))
            .contains("apiUrl of sources.git must start with https://")
            .contains("JIRA_URL must start with https://")
    }

    @Test
    fun `a template that is empty or no JSON object is refused`() {
        assertThat(refusal(" ")).contains("cannot be empty")
        assertThat(refusal("[1]")).contains("is a JSON object")
        assertThat(refusal("{not json")).contains("is a JSON object")
    }

    @Test
    fun `a value is stored as its own save stores it, and any other setting passes unchanged`() {
        val tree = seededTree()
        (tree[SourceSettingKeys.FIGMA] as ObjectNode).put("apiUrl", "https://api.figma.com/")
        tree.put("JIRA_URL", "https://acme.atlassian.net")

        val saved = mapper.readTree(template().validate(key, mapper.writerWithDefaultPrettyPrinter().writeValueAsString(tree)))

        assertThat(saved[SourceSettingKeys.FIGMA]["apiUrl"].asText()).isEqualTo("https://api.figma.com")
        assertThat(saved["JIRA_URL"].asText()).isEqualTo("https://acme.atlassian.net")
        assertThat(template().validate("delivery.base-branch", " main ")).isEqualTo(" main ")
    }

    @Test
    fun `a new organization gets the template's rows, each as its own save stores it`() {
        val rows = template(seeded).rows()

        assertThat(rows.keys).containsExactly(SourceSettingKeys.JIRA, SourceSettingKeys.GIT, SourceSettingKeys.FIGMA)
        assertThat(rows.getValue(SourceSettingKeys.FIGMA)).isEqualTo(ExampleSources.values.getValue(SourceSettingKeys.FIGMA))
        assertThat(mapper.readTree(rows.getValue(SourceSettingKeys.GIT))).isEqualTo(seededTree()[SourceSettingKeys.GIT])
    }

    @Test
    fun `a template no save would take stops a new organization before anything is made, naming nothing of it`() {
        for (stored in listOf("""{"sources.jira":{}}""", null)) {
            assertThatThrownBy { template(stored).rows() }
                .`as`("$stored")
                .isInstanceOf(IllegalStateException::class.java)
                .hasMessage("Cruise can't create organizations right now — the Cruise team has been told.")
        }
    }

    @Test
    fun `its row cannot be deleted, any other can`() {
        val row = SettingsEntry(key = key, value = seeded, category = SettingsCategory.DELIVERY_SETTING)

        assertThatThrownBy {
            template().checkDeletable(
                row,
            )
        }.isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("cannot be deleted")
        template().checkDeletable(
            SettingsEntry(key = "delivery.base-branch", value = "main", category = SettingsCategory.DELIVERY_SETTING, orgId = UUID.randomUUID()),
        )
    }
}
