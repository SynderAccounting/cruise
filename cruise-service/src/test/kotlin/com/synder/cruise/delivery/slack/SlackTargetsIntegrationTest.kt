package com.synder.cruise.delivery.slack

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.settings.domain.SettingsCategory
import com.synder.cruise.settings.domain.SettingsEntry
import com.synder.cruise.settings.repository.SettingsRepository
import com.synder.cruise.tenancy.SeedTenancy
import com.synder.cruise.tenancy.TenancyFixture
import com.synder.cruise.tenancy.TenantContext
import com.synder.cruise.tenancy.domain.OrganizationStatus
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
import java.time.Instant
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.context.ActiveProfiles

/**
 * Which project a Slack request URL's organization sends its tasks to: the one
 * `slack.project` names while it is live, else the oldest live one; nothing for an unknown organization, one that is not
 * ACTIVE, or one with no live project. Acme (web, api) and Globex (web) from [TenancyFixture]; the seed organization is there already.
 */
@SpringBootTest(properties = ["spring.quartz.auto-startup=false"])
@ActiveProfiles("test")
@Tag("integration")
class SlackTargetsIntegrationTest {
    @Autowired lateinit var organizations: OrganizationRepository

    @Autowired lateinit var projects: ProjectRepository

    @Autowired lateinit var settingsRows: SettingsRepository

    @Autowired lateinit var resolver: DeliverySettingsResolver

    @Autowired lateinit var targets: SlackTargets

    @Autowired lateinit var validator: SlackProjectValidator

    private lateinit var fixture: TenancyFixture

    @BeforeEach
    fun setUp() {
        fixture = TenancyFixture(organizations, projects, "slack-targets")
        resolver.evict()
    }

    @AfterEach
    fun tearDown() {
        settingsRows.findAllByKey(DeliverySettingKeys.SLACK_PROJECT).filter { it.orgId == fixture.acme.id }.forEach(settingsRows::delete)
        fixture.close()
        resolver.evict()
    }

    @Test
    fun `with no Slack project set, the organization's oldest live project takes the tasks`() {
        val target = requireNotNull(targets.resolve("acme-slack-targets"))

        assertThat(target.tenant).isEqualTo(fixture.acmeWeb)
        assertThat(target.projectId).isEqualTo(fixture.acmeWeb.projectId)
        assertThat(target.projectName).isEqualTo("Web")
        assertThat(target.organizationName).isEqualTo("Acme")
    }

    @Test
    fun `the project slack-project names takes the tasks, in any case, and an empty value is the first project`() {
        slackProject("API")
        assertThat(targets.resolve("acme-slack-targets")?.tenant).isEqualTo(fixture.acmeApi)

        slackProject("")
        assertThat(targets.resolve("acme-slack-targets")?.tenant).isEqualTo(fixture.acmeWeb)
    }

    @Test
    fun `an archived Slack project gives way to the oldest live one, and no live project at all is no target`() {
        slackProject("api")
        archive(fixture.acmeApi.projectId!!)
        assertThat(targets.resolve("acme-slack-targets")?.tenant).isEqualTo(fixture.acmeWeb)

        archive(fixture.acmeWeb.projectId!!)
        assertThat(targets.resolve("acme-slack-targets")).isNull()
    }

    /** The request is refused as a bad signature is; only the log says why, for a manager's mistyped URL. */
    @Test
    fun `an unknown organization, or one that is not active, has no target, and the log says which`() {
        val log = ListAppender<ILoggingEvent>().apply { start() }
        val slackLog = LoggerFactory.getLogger("com.synder.cruise.delivery.slack") as Logger
        slackLog.addAppender(log)
        try {
            assertThat(targets.resolve("no-such-organization")).isNull()

            organizations.save(organizations.findById(fixture.globex.id!!).get().apply { status = OrganizationStatus.SUSPENDED })
            assertThat(targets.resolve("globex-slack-targets")).isNull()
            assertThat(targets.resolve("odd slug\nforged line")).isNull()
        } finally {
            slackLog.detachAppender(log)
        }

        assertThat(log.list.map { it.level }).containsOnly(Level.INFO)
        assertThat(log.list.map { it.formattedMessage }).containsExactly(
            "Slack: a request for organization 'no-such-organization' refused (401): no organization has this slug",
            "Slack: a request for organization 'globex-slack-targets' refused (401): Globex is suspended",
            "Slack: a request for organization 'odd?slug?forged?line' refused (401): no organization has this slug",
        )
    }

    /** The migration names the seed project as the seed organization's Slack project, so its Slack app's tasks go there. */
    @Test
    fun `the seed organization's Slack project is the seed project`() {
        val target = requireNotNull(targets.resolve("seed"))

        assertThat(target.tenant.orgId).isEqualTo(SeedTenancy.ORG_ID)
        assertThat(target.projectId).isEqualTo(SeedTenancy.PROJECT_ID)
        val row = settingsRows.findAllByKey(DeliverySettingKeys.SLACK_PROJECT).single { it.orgId == SeedTenancy.ORG_ID }
        assertThat(row.value).isEqualTo("seed")
        assertThat(row.projectId).isNull()
    }

    @Test
    fun `slack-project takes empty or the key of one of the open organization's live projects, as the project spells it`() {
        TenantContext.run(fixture.acmeWeb) {
            assertThat(validator.validate(DeliverySettingKeys.SLACK_PROJECT, " API ")).isEqualTo("api")
            assertThat(validator.validate(DeliverySettingKeys.SLACK_PROJECT, "  ")).isEmpty()
            assertThatThrownBy { validator.validate(DeliverySettingKeys.SLACK_PROJECT, "seed") }
                .isInstanceOf(IllegalArgumentException::class.java)
                .hasMessageContaining("web, api")
            archive(fixture.acmeApi.projectId!!)
            assertThatThrownBy { validator.validate(DeliverySettingKeys.SLACK_PROJECT, "api") }.isInstanceOf(IllegalArgumentException::class.java)
            assertThat(validator.validate(DeliverySettingKeys.BASE_BRANCH, " main ")).isEqualTo(" main ")
        }
    }

    private fun slackProject(value: String) {
        val existing = settingsRows.findAllByKey(DeliverySettingKeys.SLACK_PROJECT).firstOrNull { it.orgId == fixture.acme.id }
        if (existing != null) {
            existing.value = value
            settingsRows.save(existing)
        } else {
            settingsRows.save(
                SettingsEntry(
                    key = DeliverySettingKeys.SLACK_PROJECT,
                    value = value,
                    category = SettingsCategory.DELIVERY_SETTING,
                    orgId = fixture.acme.id,
                ),
            )
        }
        resolver.evict()
    }

    private fun archive(projectId: java.util.UUID) {
        projects.save(projects.findById(projectId).get().apply { archivedAt = Instant.now() })
    }
}
