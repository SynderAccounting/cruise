package com.synder.cruise.tenancy

import com.synder.cruise.delivery.engine.ClaudeCreditPatterns
import com.synder.cruise.delivery.engine.ClaudePauseRetry
import com.synder.cruise.security.SignupMode
import com.synder.cruise.security.service.NewOrganizationTemplate
import com.synder.cruise.settings.domain.SettingLevel
import com.synder.cruise.settings.domain.SettingScopes
import com.synder.cruise.settings.domain.SettingsCategory
import com.synder.cruise.tenancy.domain.ProjectKeys
import java.util.UUID
import javax.sql.DataSource
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.ActiveProfiles

/**
 * The shape tenancy gives the database: the constraints of organizations, projects and their rows, and the platform's own
 * settings — as the baseline builds them, with the tests' organization in it (test-changelog).
 */
@SpringBootTest(properties = ["spring.quartz.auto-startup=false"])
@ActiveProfiles("test")
@Tag("integration")
class TenancyMigrationIntegrationTest {
    @Autowired lateinit var dataSource: DataSource

    @Autowired lateinit var template: NewOrganizationTemplate

    private val jdbc by lazy { JdbcTemplate(dataSource) }

    @Test
    fun `the seed organization exists, active, with its project in a directory of its own`() {
        val org = jdbc.queryForMap("SELECT slug, name, status, local_sessions FROM organizations WHERE id = ?", SeedTenancy.ORG_ID)
        assertThat(org["slug"]).isEqualTo("seed")
        assertThat(org["name"]).isEqualTo("Seed")
        assertThat(org["status"]).isEqualTo("ACTIVE")
        assertThat(org["local_sessions"]).isEqualTo(true)

        val project = jdbc.queryForMap("SELECT org_id, key, name, storage_key FROM projects WHERE id = ?", SeedTenancy.PROJECT_ID)
        assertThat(project["org_id"]).isEqualTo(SeedTenancy.ORG_ID)
        assertThat(project["key"]).isEqualTo("seed")
        assertThat(project["name"]).isEqualTo("Seed")
        assertThat(project["storage_key"]).isEqualTo(ProjectKeys.storageKey("seed", "seed") { false })
    }

    @Test
    fun `a project's storage key is a directory name of its own`() {
        // A project key of its own each time: a key wrongly let in must not make the next insert fail for another reason.
        fun insert(storageKey: String) =
            runCatching {
                jdbc.update(
                    "INSERT INTO projects (org_id, key, name, storage_key) VALUES (?, ?, 'Storage key check', ?)",
                    SeedTenancy.ORG_ID,
                    "check-${UUID.randomUUID().toString().take(8)}",
                    storageKey,
                )
            }

        for (refused in listOf("", "..", "../seed", "acme/web", "Acme", "-acme", "acme_web", " acme")) {
            assertThat(insert(refused).isFailure).describedAs(refused).isTrue()
        }
        try {
            assertThat(insert("acme-2-web").isSuccess).isTrue()
        } finally {
            jdbc.update("DELETE FROM projects WHERE storage_key = 'acme-2-web'")
        }
    }

    /**
     * A key is a project's address, which a request names in any case: lower-case letters, digits and hyphens
     * only, so no two keys of an organization are one address.
     */
    @Test
    fun `a project's key is lower-case letters, digits and hyphens, with a letter or a digit at either end`() {
        fun insert(key: String) =
            runCatching {
                jdbc.update(
                    "INSERT INTO projects (org_id, key, name, storage_key) VALUES (?, ?, 'Key check', ?)",
                    SeedTenancy.ORG_ID,
                    key,
                    "key-check-${UUID.randomUUID().toString().take(8)}",
                )
            }

        try {
            for (refused in listOf("QA", "Seed2", "-qa", "qa-", "qa_auto", "qa auto", "")) {
                assertThat(insert(refused).isFailure).describedAs(refused).isTrue()
            }
            for (allowed in listOf("q", "qa-automation", "2026", "a".repeat(40))) {
                assertThat(insert(allowed).isSuccess).describedAs(allowed).isTrue()
            }
        } finally {
            jdbc.update("DELETE FROM projects WHERE name = 'Key check'")
        }
    }

    /** QA is the seed organization's alone — every other organization, a new one included, has none. */
    @Test
    fun `QA is the seed organization's, and an organization made without saying has none`() {
        val column =
            jdbc.queryForMap(
                "SELECT data_type, is_nullable, column_default FROM information_schema.columns " +
                    "WHERE table_name = 'organizations' AND column_name = 'qa_enabled'",
            )
        val other = UUID.randomUUID()
        jdbc.update("INSERT INTO organizations (id, slug, name, status) VALUES (?, ?, 'Other', 'ACTIVE')", other, "qa-other-$other")
        try {
            assertThat(column["data_type"]).isEqualTo("boolean")
            assertThat(column["is_nullable"]).isEqualTo("NO")
            assertThat(column["column_default"]).isEqualTo("false")
            assertThat(jdbc.queryForObject("SELECT qa_enabled FROM organizations WHERE id = ?", Boolean::class.java, SeedTenancy.ORG_ID)).isTrue()
            assertThat(jdbc.queryForObject("SELECT qa_enabled FROM organizations WHERE id = ?", Boolean::class.java, other)).isFalse()
        } finally {
            jdbc.update("DELETE FROM organizations WHERE id = ?", other)
        }
    }

    /**
     * A pause of a Claude subscription names its organization and, for a project's own token, its project — both
     * deleted with it — and the person who resumed it, forgotten with their account; one open pause per token of an
     * organization, any number of ended ones.
     */
    @Test
    fun `a Claude subscription has one open pause at a time, and its pauses go with its organization`() {
        val onDelete =
            jdbc
                .queryForList(
                    "SELECT a.attname, c.confdeltype FROM pg_constraint c " +
                        "JOIN pg_attribute a ON a.attrelid = c.conrelid AND a.attnum = c.conkey[1] " +
                        "WHERE c.conrelid = 'claude_credit_pauses'::regclass AND c.contype = 'f'",
                ).associate { it["attname"] as String to it["confdeltype"].toString() }
        val other = UUID.randomUUID()
        jdbc.update("INSERT INTO organizations (id, slug, name, status) VALUES (?, ?, 'Other', 'ACTIVE')", other, "pause-other-$other")
        val open = "INSERT INTO claude_credit_pauses (org_id, token_fingerprint, reason) VALUES (?, 'f00d', 'out')"
        val ended = "INSERT INTO claude_credit_pauses (org_id, token_fingerprint, reason, resumed_at) VALUES (?, 'f00d', 'out', now())"
        try {
            jdbc.update(open, other)
            assertThat(runCatching { jdbc.update(open, other) }.isFailure).describedAs("a second open pause").isTrue()
            jdbc.update(ended, other)
            jdbc.update(ended, other)
        } finally {
            jdbc.update("DELETE FROM organizations WHERE id = ?", other)
        }

        assertThat(onDelete).containsExactlyInAnyOrderEntriesOf(mapOf("org_id" to "c", "project_id" to "c", "resumed_by" to "n"))
        assertThat(jdbc.queryForObject("SELECT count(*) FROM claude_credit_pauses WHERE org_id = ?", Int::class.java, other)).isZero()
    }

    /**
     * The company domains are one platform row, holding the tests' own domain, which the tests' changelog writes over the
     * seeded one (test-changelog/test-master.xml); its description says what the list is.
     */
    @Test
    fun `the company domains are one platform row`() {
        val rows =
            jdbc.queryForList(
                "SELECT value, category, encrypted, org_id, project_id, description FROM settings WHERE key = 'platform.company-domains'",
            )

        assertThat(rows).hasSize(1)
        assertThat(rows[0]["org_id"]).isNull()
        assertThat(rows[0]["project_id"]).isNull()
        assertThat(rows[0]["category"]).isEqualTo("DELIVERY_SETTING")
        assertThat(rows[0]["encrypted"]).isEqualTo(false)
        assertThat(DomainLists.parse(rows[0]["value"] as String)).containsExactly("acme.example")
        assertThat(rows[0]["description"] as String)
            .startsWith("Company domains (a JSON array): addresses of a company's Google Workspace.")
            .contains("no mailed link sets their password (one set earlier still works)")
            .doesNotContain("legacy mode")
    }

    /**
     * Who may make a new account — CLOSED, as before — the two pages under "Create account", none yet, and
     * Google's consumer domains as Google documents them.
     */
    @Test
    fun `the sign-up mode is CLOSED, its two pages are empty and Google's consumer domains are Gmail's - platform rows`() {
        val keys = listOf("platform.signup-mode", "platform.terms-url", "platform.privacy-url", "platform.google-consumer-domains")
        val rows =
            jdbc
                .queryForList(
                    "SELECT key, value, category, encrypted, org_id, project_id, description FROM settings " +
                        "WHERE key IN (${keys.joinToString { "'$it'" }})",
                ).associateBy { it["key"] as String }

        assertThat(rows.keys).containsExactlyInAnyOrderElementsOf(keys)
        assertThat(rows.values).allSatisfy {
            assertThat(it["org_id"]).isNull()
            assertThat(it["project_id"]).isNull()
            assertThat(it["category"]).isEqualTo("DELIVERY_SETTING")
            assertThat(it["encrypted"]).isEqualTo(false)
        }
        assertThat(SignupMode.parse(rows.getValue("platform.signup-mode")["value"] as String)).isEqualTo(SignupMode.CLOSED)
        // The description names the company domains, no longer the legacy ones.
        assertThat(rows.getValue("platform.signup-mode")["description"] as String)
            .contains("CLOSED (only people of the company domains, by Google, and anyone with an open invitation)")
            .doesNotContain("legacy")
        assertThat(rows.getValue("platform.terms-url")["value"]).isEqualTo("")
        assertThat(rows.getValue("platform.privacy-url")["value"]).isEqualTo("")
        val consumer = rows.getValue("platform.google-consumer-domains")
        assertThat(DomainLists.parse(consumer["value"] as String)).containsExactly("gmail.com", "googlemail.com")
        assertThat(consumer["description"] as String).contains("developers.google.com/identity/gsi/web/guides/verify-google-id-token")
    }

    /**
     * The settings a new organization starts with — a platform row the template's own check takes
     * as it is, holding the three connectors a new organization cannot do without, and the four project settings each new
     * organization's projects follow, after them — the files a pull request's growth leaves out last — with a description
     * that says a project's setting may be in it.
     */
    @Test
    fun `the new-organization template is a platform row its check takes`() {
        val rows =
            jdbc.queryForList(
                "SELECT value, category, encrypted, org_id, project_id, description FROM settings WHERE key = 'platform.new-organization-settings'",
            )

        assertThat(rows).hasSize(1)
        assertThat(rows[0]["org_id"]).isNull()
        assertThat(rows[0]["project_id"]).isNull()
        assertThat(rows[0]["category"]).isEqualTo("DELIVERY_SETTING")
        assertThat(rows[0]["encrypted"]).isEqualTo(false)
        assertThat(template.validate("platform.new-organization-settings", rows[0]["value"] as String)).isEqualTo(rows[0]["value"])
        assertThat(template.rows().keys).containsExactly(
            "sources.jira",
            "sources.git",
            "sources.figma",
            "delivery.models-by-phase",
            "delivery.engine-auth",
            "delivery.max-turns-per-phase",
            "delivery.pr-growth-uncounted-paths",
        )
        assertThat(rows[0]["description"] as String)
            .contains("an organization's setting, or a project's, which each of its projects follows until it sets its own")
            .doesNotContain("organization settings (no secrets)")
    }

    /** How many projects an organization may have — 5, archived ones counted. A platform row. */
    @Test
    fun `the project cap is 5, a platform row`() {
        val rows =
            jdbc.queryForList(
                "SELECT value, category, encrypted, org_id, project_id FROM settings WHERE key = 'platform.max-projects-per-organization'",
            )

        assertThat(rows).hasSize(1)
        assertThat(rows[0]["value"]).isEqualTo("5")
        assertThat(rows[0]["org_id"]).isNull()
        assertThat(rows[0]["project_id"]).isNull()
        assertThat(rows[0]["category"]).isEqualTo("DELIVERY_SETTING")
        assertThat(rows[0]["encrypted"]).isEqualTo(false)
    }

    /** How many organizations one person may create, archived ones not counted — 3, a platform row. */
    @Test
    fun `the organizations a person may create are 3, a platform row`() {
        val rows =
            jdbc.queryForList(
                "SELECT value, category, encrypted, org_id, project_id FROM settings WHERE key = 'platform.organizations-per-person'",
            )

        assertThat(rows).hasSize(1)
        assertThat(rows[0]["value"]).isEqualTo("3")
        assertThat(rows[0]["org_id"]).isNull()
        assertThat(rows[0]["project_id"]).isNull()
        assertThat(rows[0]["category"]).isEqualTo("DELIVERY_SETTING")
        assertThat(rows[0]["encrypted"]).isEqualTo(false)
    }

    /**
     * How the portal sends email — switched off, no host, the sender and port — with the two secrets seeded
     * empty and encrypted, so that each row's description can say what the provider wants there.
     */
    @Test
    fun `the email settings are nine platform rows, switched off, the two secrets empty and encrypted`() {
        val secrets = setOf("platform.email.smtp-username", "platform.email.smtp-password")
        val rows =
            jdbc
                .queryForList("SELECT key, value, encrypted, description, org_id, project_id FROM settings WHERE key LIKE 'platform.email.%'")
                .associate { it["key"] as String to it }

        assertThat(rows.keys).containsExactlyInAnyOrder(
            "platform.email.enabled",
            "platform.email.smtp-host",
            "platform.email.smtp-port",
            "platform.email.smtp-tls",
            "platform.email.smtp-username",
            "platform.email.smtp-password",
            "platform.email.from-address",
            "platform.email.from-name",
            "platform.email.reply-to",
        )
        rows.forEach { (key, row) ->
            assertThat(row["org_id"]).describedAs(key).isNull()
            assertThat(row["project_id"]).describedAs(key).isNull()
            assertThat(row["encrypted"]).describedAs(key).isEqualTo(key in secrets)
            assertThat(row["description"] as String?).describedAs(key).isNotBlank()
        }
        assertThat(rows.mapValues { it.value["value"] }).containsAllEntriesOf(
            mapOf(
                "platform.email.enabled" to "false",
                "platform.email.smtp-host" to "",
                "platform.email.smtp-port" to "587",
                "platform.email.smtp-tls" to "STARTTLS",
                "platform.email.smtp-username" to "",
                "platform.email.smtp-password" to "",
                "platform.email.from-name" to "Cruise",
                "platform.email.reply-to" to "",
            ),
        )
        assertThat(rows.getValue("platform.email.from-address")["value"] as String)
            .describedAs("the sender: one address, with no name around it")
            .matches("""[^@\s<>]+@[^@\s<>]+""")
    }

    /** The server's patterns of a Claude credit running out, one platform row, a JSON array that compiles. */
    @Test
    fun `the patterns of a Claude credit running out are one platform row`() {
        val rows =
            jdbc.queryForList(
                "SELECT value, category, encrypted, org_id, project_id FROM settings WHERE key = 'delivery.claude-credit-exhausted-patterns'",
            )

        assertThat(rows).hasSize(1)
        assertThat(rows[0]["org_id"]).isNull()
        assertThat(rows[0]["project_id"]).isNull()
        assertThat(rows[0]["category"]).isEqualTo("DELIVERY_SETTING")
        assertThat(rows[0]["encrypted"]).isEqualTo(false)
        val patterns = ClaudeCreditPatterns.compile(rows[0]["value"] as String) { throw AssertionError(it) }
        assertThat(patterns).hasSize(5)
    }

    /**
     * The server's patterns of a refused API key, of a rate limit the CLI gave up on and of a refused subscription
     * token, one platform row each, JSON arrays that compile and
     * match the CLI's and the API's words.
     */
    @Test
    fun `the patterns of a refused Claude API key, of its rate limit and of a refused token are one platform row each`() {
        val expected =
            mapOf(
                "delivery.claude-invalid-key-patterns" to listOf("Invalid API key · Fix external API key", "authentication_error", "API Error: 401"),
                "delivery.claude-rate-limit-patterns" to
                    listOf("API Error: Request rejected (429) · Too Many Requests", "rate_limit_error", "Repeated 529 Overloaded errors"),
                "delivery.claude-invalid-token-patterns" to
                    listOf(
                        "authentication_failed",
                        "Failed to authenticate. API Error: 401 Invalid bearer token",
                        "Failed to authenticate. API Error: 401 OAuth access token is invalid.",
                    ),
            )
        expected.forEach { (key, said) ->
            val rows = jdbc.queryForList("SELECT value, category, encrypted, org_id, project_id FROM settings WHERE key = ?", key)

            assertThat(rows).describedAs(key).hasSize(1)
            assertThat(rows[0]["org_id"]).isNull()
            assertThat(rows[0]["project_id"]).isNull()
            assertThat(rows[0]["category"]).isEqualTo("DELIVERY_SETTING")
            assertThat(rows[0]["encrypted"]).isEqualTo(false)
            val patterns = ClaudeCreditPatterns.compile(rows[0]["value"] as String, key) { throw AssertionError(it) }
            said.forEach { words -> assertThat(patterns.any { it.containsMatchIn(words) }).describedAs("$key: $words").isTrue() }
            assertThat(patterns.none { it.containsMatchIn("Credit balance is too low") }).describedAs(key).isTrue()
        }
    }

    /**
     * A pause says why it pauses: one that names nothing is a subscription's usage limit, a refused subscription token is a
     * kind too, and a kind nobody knows is refused.
     */
    @Test
    fun `a pause written with no kind is a subscription's usage limit, and only the five kinds are taken`() {
        val other = UUID.randomUUID()
        jdbc.update("INSERT INTO organizations (id, slug, name, status) VALUES (?, ?, 'Other', 'ACTIVE')", other, "pause-kind-$other")
        try {
            jdbc.update("INSERT INTO claude_credit_pauses (org_id, token_fingerprint, reason) VALUES (?, 'f00d', 'out')", other)
            assertThat(jdbc.queryForObject("SELECT kind FROM claude_credit_pauses WHERE org_id = ?", String::class.java, other))
                .isEqualTo("USAGE_LIMIT")
            jdbc.update("INSERT INTO claude_credit_pauses (org_id, token_fingerprint, kind) VALUES (?, 'beef', 'INVALID_KEY')", other)
            jdbc.update("INSERT INTO claude_credit_pauses (org_id, token_fingerprint, kind) VALUES (?, 'babe', 'INVALID_TOKEN')", other)
            assertThat(
                runCatching {
                    jdbc.update(
                        "INSERT INTO claude_credit_pauses (org_id, token_fingerprint, kind) VALUES (?, 'cafe', 'NONSENSE')",
                        other,
                    )
                }.isFailure,
            ).isTrue()
        } finally {
            jdbc.update("DELETE FROM organizations WHERE id = ?", other)
        }
    }

    /**
     * Auto-resume: a pause may name the moment it ends by itself (`resume_at`; empty, only a manager ends it). Past
     * that moment it still holds its token's one open place until it is marked ended — resumed at that moment, by nobody —
     * and then the token's next pause fits.
     */
    @Test
    fun `a pause marked ended by itself makes way for the next pause of its token`() {
        val column =
            jdbc.queryForMap(
                "SELECT data_type, is_nullable FROM information_schema.columns " +
                    "WHERE table_name = 'claude_credit_pauses' AND column_name = 'resume_at'",
            )
        val other = UUID.randomUUID()
        jdbc.update("INSERT INTO organizations (id, slug, name, status) VALUES (?, ?, 'Other', 'ACTIVE')", other, "pause-reset-$other")
        val reset =
            "INSERT INTO claude_credit_pauses (org_id, token_fingerprint, reason, resume_at) " +
                "VALUES (?, 'f00d', 'out', now() - interval '1 minute')"
        try {
            jdbc.update(reset, other)
            assertThat(runCatching { jdbc.update(reset, other) }.isFailure).describedAs("past its reset, not marked ended yet").isTrue()
            jdbc.update("UPDATE claude_credit_pauses SET resumed_at = resume_at WHERE org_id = ? AND resumed_at IS NULL", other)
            jdbc.update(reset, other)
            val open =
                jdbc.queryForObject(
                    "SELECT count(*) FROM claude_credit_pauses WHERE org_id = ? AND resumed_at IS NULL",
                    Int::class.java,
                    other,
                )
            assertThat(open).isEqualTo(1)
        } finally {
            jdbc.update("DELETE FROM organizations WHERE id = ?", other)
        }

        assertThat(column["data_type"]).isEqualTo("timestamp with time zone")
        assertThat(column["is_nullable"]).isEqualTo("YES")
    }

    /** How long a pause lasts when the CLI gives no reset time — one platform row, 60 minutes. */
    @Test
    fun `a pause lasts 60 minutes when the CLI gives no reset time - one platform row`() {
        val rows =
            jdbc.queryForList(
                "SELECT value, category, encrypted, org_id, project_id FROM settings WHERE key = 'delivery.claude-pause-retry-minutes'",
            )

        assertThat(rows).hasSize(1)
        assertThat(rows[0]["org_id"]).isNull()
        assertThat(rows[0]["project_id"]).isNull()
        assertThat(rows[0]["category"]).isEqualTo("DELIVERY_SETTING")
        assertThat(rows[0]["encrypted"]).isEqualTo(false)
        assertThat(ClaudePauseRetry.minutesOf(rows[0]["value"] as String)).isEqualTo(60)
    }

    /** Who archived a project, for the Projects page; deleting their account forgets them (ON DELETE SET NULL). */
    @Test
    fun `a project names who archived it, and forgets them with their account`() {
        val column =
            jdbc.queryForMap(
                "SELECT data_type, is_nullable FROM information_schema.columns WHERE table_name = 'projects' AND column_name = 'archived_by'",
            )
        val onDelete =
            jdbc.queryForObject(
                "SELECT c.confdeltype FROM pg_constraint c JOIN pg_attribute a ON a.attrelid = c.conrelid AND a.attnum = c.conkey[1] " +
                    "WHERE c.conrelid = 'projects'::regclass AND c.contype = 'f' AND a.attname = 'archived_by'",
                String::class.java,
            )

        assertThat(column["data_type"]).isEqualTo("uuid")
        assertThat(column["is_nullable"]).isEqualTo("YES")
        assertThat(onDelete).isEqualTo("n")
    }

    /**
     * A person may hold memberships of several organizations — and
     * one membership per organization still. The lookups by person keep an index of their own.
     */
    @Test
    fun `a person's memberships are indexed by person, one per organization, no longer one in all`() {
        val constraints = jdbc.queryForList("SELECT conname FROM pg_constraint WHERE conrelid = 'org_members'::regclass", String::class.java)
        val indexes = jdbc.queryForList("SELECT indexname FROM pg_indexes WHERE tablename = 'org_members'", String::class.java)

        assertThat(constraints).contains("uq_org_members_org_user").doesNotContain("uq_org_members_user")
        assertThat(indexes).contains("ix_org_members_user", "uq_org_members_org_user").doesNotContain("uq_org_members_user")
        assertThat(
            jdbc.queryForObject("SELECT indexdef FROM pg_indexes WHERE indexname = 'ix_org_members_user'", String::class.java),
        ).doesNotContain("UNIQUE").contains("(user_id)")
    }

    /**
     * A person's GitHub token per project — one per person and project, gone with the account or the project, and
     * looked up by project through an index of its own.
     */
    @Test
    fun `a person's token per project is one per project, and goes with the account or the project`() {
        val constraints = jdbc.queryForList("SELECT conname FROM pg_constraint WHERE conrelid = 'user_project_tokens'::regclass", String::class.java)
        val cascades =
            jdbc.queryForList(
                "SELECT confrelid::regclass::text || ' ' || confdeltype::text FROM pg_constraint WHERE conrelid = 'user_project_tokens'::regclass AND contype = 'f'",
                String::class.java,
            )
        val indexes = jdbc.queryForList("SELECT indexname FROM pg_indexes WHERE tablename = 'user_project_tokens'", String::class.java)

        assertThat(constraints).contains("uq_user_project_tokens")
        assertThat(cascades).containsExactlyInAnyOrder("users c", "projects c")
        assertThat(indexes).contains("ix_user_project_tokens_project")
        assertThat(
            jdbc.queryForObject(
                "SELECT character_maximum_length FROM information_schema.columns WHERE table_name = 'user_project_tokens' AND column_name = 'github_token'",
                Int::class.java,
            ),
        ).isEqualTo(1000)
    }

    @Test
    fun `an organization's status is one of the four`() {
        val refused =
            runCatching {
                jdbc.update("INSERT INTO organizations (slug, name, status) VALUES ('bad-status', 'Bad', 'SLEEPING')")
            }
        assertThat(refused.isFailure).isTrue()
    }

    private val projectTables =
        listOf(
            "delivery_tasks",
            "delivery_repos",
            "delivery_agents",
            "chats",
            "chat_messages",
            "delivery_repo_targets",
            "delivery_phase_timings",
            "delivery_feedback",
            "delivery_insights",
            "delivery_qa_clarifications",
            "delivery_task_log_archive",
            "jira_handovers",
            "source_snapshots",
            "source_items",
            "task_snapshot_reading",
            "research_conflicts",
            "needs_human_flags",
            "pr_file_baselines",
            "delivery_bug_fixes",
            "delivery_bug_fix_prs",
            "delivery_bug_fix_feedback",
            "phase_executions",
            "session_prompts",
            "task_slack_channels",
            "slack_questions",
        )

    @Test
    fun `every table of a project's data names its project, always`() {
        for (table in projectTables) {
            val column =
                jdbc.queryForMap(
                    "SELECT column_default, is_nullable FROM information_schema.columns WHERE table_name = ? AND column_name = 'project_id'",
                    table,
                )
            assertThat(column["column_default"]).describedAs(table).isNull()
            assertThat(column["is_nullable"]).describedAs(table).isEqualTo("NO")
        }
    }

    /** One row of a key per level: NULLS NOT DISTINCT makes two platform rows of a key, or two of one organization's, collide too. */
    @Test
    fun `a setting is set once on each level`() {
        val insert =
            "INSERT INTO settings (key, value, category, encrypted, org_id, project_id) VALUES ('ck-settings-once', 'v', 'DELIVERY_SETTING', false, ?, ?)"
        try {
            for ((org, project) in listOf(null to null, SeedTenancy.ORG_ID to null, SeedTenancy.ORG_ID to SeedTenancy.PROJECT_ID)) {
                jdbc.update(insert, org, project)
                assertThat(runCatching { jdbc.update(insert, org, project) }.isFailure).describedAs("org $org, project $project").isTrue()
            }
        } finally {
            jdbc.update("DELETE FROM settings WHERE key = 'ck-settings-once'")
        }
    }

    @Test
    fun `settings and the audit log can name an organization and a project`() {
        for (table in listOf("settings", "audit_logs")) {
            val columns =
                jdbc.queryForList(
                    "SELECT column_name FROM information_schema.columns WHERE table_name = ? AND column_name IN ('org_id', 'project_id')",
                    String::class.java,
                    table,
                )
            assertThat(columns).describedAs(table).containsExactlyInAnyOrder("org_id", "project_id")
        }
        val projectWithoutOrganization =
            runCatching {
                jdbc.update(
                    "INSERT INTO settings (key, value, category, encrypted, project_id) VALUES ('ck-settings-level', 'v', 'DELIVERY_SETTING', false, ?)",
                    SeedTenancy.PROJECT_ID,
                )
            }
        assertThat(projectWithoutOrganization.isFailure).isTrue()
    }

    /** Every audit row belongs to an organization: none is left with a NULL org_id. */
    @Test
    fun `no audit log row is left without an organization`() {
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_logs WHERE org_id IS NULL", Int::class.java)).isZero()
    }

    private fun levelOfRow(key: String): String {
        val row = jdbc.queryForMap("SELECT org_id, project_id FROM settings WHERE key = ?", key)
        return when {
            row["org_id"] == null -> "PLATFORM"
            row["project_id"] == null -> "ORG"
            else -> "PROJECT"
        }
    }

    @Test
    fun `settings sit on their levels, all of the seed organization's in it and its project`() {
        assertThat(levelOfRow("delivery.max-concurrent-sessions")).isEqualTo("PLATFORM")
        assertThat(levelOfRow("JIRA_TOKEN")).isEqualTo("ORG")
        assertThat(levelOfRow("delivery.github-org")).isEqualTo("ORG")
        assertThat(levelOfRow("sources.jira")).isEqualTo("ORG")
        assertThat(levelOfRow("delivery.jira-project-key")).isEqualTo("PROJECT")
        assertThat(levelOfRow("sources.phases")).isEqualTo("PROJECT")
        assertThat(jdbc.queryForList("SELECT DISTINCT org_id FROM settings WHERE org_id IS NOT NULL", UUID::class.java))
            .containsOnly(SeedTenancy.ORG_ID)
        assertThat(jdbc.queryForList("SELECT DISTINCT project_id FROM settings WHERE project_id IS NOT NULL", UUID::class.java))
            .containsOnly(SeedTenancy.PROJECT_ID)
    }

    /**
     * Every row sits where [SettingScopes] says its key belongs, which keeps the seeded rows and [SettingScopes] in step: the
     * settings API places and guards a row by that rule, and the lookup reads a server's setting from its platform row
     * alone — a server's key seeded on a project would never be read again.
     */
    @Test
    fun `every setting sits on the level SettingScopes gives its key`() {
        val misplaced =
            jdbc
                .queryForList("SELECT key, category, org_id, project_id FROM settings")
                .filterNot { row ->
                    val place = row["org_id"] to row["project_id"]
                    when (SettingScopes.levelOf(row["key"] as String, SettingsCategory.valueOf(row["category"] as String))) {
                        SettingLevel.PLATFORM -> place == (null to null)
                        SettingLevel.ORG -> place == (SeedTenancy.ORG_ID to null)
                        SettingLevel.PROJECT -> place == (SeedTenancy.ORG_ID to SeedTenancy.PROJECT_ID)
                    }
                }.map { "${it["key"]} (org ${it["org_id"]}, project ${it["project_id"]})" }

        assertThat(misplaced).isEmpty()
    }

    /** An account holds platform roles alone; only ADMIN/USER can be left among its roles. */
    @Test
    fun `no user_roles row is left with anything but a platform role`() {
        assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM user_roles ur JOIN roles r ON r.id = ur.role_id WHERE r.scope <> 'PLATFORM'",
                Int::class.java,
            ),
        ).isZero()
    }
}
