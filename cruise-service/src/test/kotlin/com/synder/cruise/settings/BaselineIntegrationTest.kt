package com.synder.cruise.settings

import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.needshuman.service.CountedFiles
import com.synder.cruise.settings.ChangelogDatabases.Companion.update
import com.synder.cruise.sources.ExampleSources
import com.synder.cruise.sources.SourceSettingKeys
import java.sql.Connection
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test

/**
 * The change log on databases of its own, with no test data: a new database gets the schema and the reference data and
 * nothing of anybody's; a database that has the tables already only records them, with not a row touched; and one that
 * recorded them before they took in later changes starts with nothing run again.
 */
@Tag("integration")
class BaselineIntegrationTest {
    @Test
    fun `a new database gets the schema and the reference data, and nothing of anybody's`() {
        databases.onNewDatabase { db ->
            update(db)

            // The schema's and the reference data's own rows: a change set after them is its own test's.
            assertThat(db.column("SELECT id || ' ' || exectype FROM databasechangelog WHERE id IN $OWN ORDER BY orderexecuted"))
                .containsExactly("001-schema EXECUTED", "002-reference-data EXECUTED")
            assertThat(db.column("SELECT name || ' ' || scope FROM roles ORDER BY name")).containsExactly(
                "ADMIN PLATFORM",
                "DEMO PLATFORM",
                "DEVELOPER PROJECT",
                "LEAD PROJECT",
                "MANAGER ORG",
                "PRODUCT_OWNER PROJECT",
                "PROJECT_MANAGER PROJECT",
                "QA PROJECT",
                "USER PLATFORM",
            )
            for (table in listOf("organizations", "projects", "users", "org_integrations", "prompt_templates", "delivery_tasks")) {
                assertThat(db.count(table)).describedAs(table).isZero()
            }
            assertThat(db.count("settings")).isPositive()
            assertThat(db.count("settings WHERE org_id IS NOT NULL OR project_id IS NOT NULL")).describedAs("a setting of an organization").isZero()
            // What an installation says about itself is its administrator's to say: no sender, no company domain.
            assertThat(db.column("SELECT value FROM settings WHERE key = 'platform.email.from-address'")).containsExactly("")
            assertThat(db.column("SELECT value FROM settings WHERE key = 'platform.company-domains'")).containsExactly("[]")
            assertThat(db.column("SELECT value FROM settings WHERE key = 'platform.email.enabled'")).containsExactly("false")
            // A new installation is open: its first administrator makes the first organization with nothing to switch.
            assertThat(db.column("SELECT value FROM settings WHERE key = 'platform.signup-mode'")).containsExactly("OPEN")
            // A new organization runs Claude on an API key.
            assertThat(
                db.column(
                    "SELECT value::jsonb #>> '{delivery.engine-auth,anthropic,method}' FROM settings WHERE key = 'platform.new-organization-settings'",
                ),
            ).containsExactly("apikey")
            // No seeded description names one engine for every engine's setting, one repository or one email provider.
            assertThat(db.column("SELECT description FROM settings WHERE key = 'delivery.max-concurrent-sessions'"))
                .containsExactly("Max agent sessions running at once")
            assertThat(db.column("SELECT coalesce(description, '') FROM settings WHERE key NOT LIKE 'delivery.claude-%'"))
                .noneMatch { it.contains("Claude") || it.contains("Mandrill") || it.contains("Mailchimp") || it.contains(" core") }
            // The chat tables carry their own names, constraints included.
            assertThat(db.count("pg_constraint WHERE conname LIKE '%brainstorm%'")).isZero()

            val before = db.fingerprint()
            val recorded = db.count("databasechangelog")
            update(db)
            assertThat(db.fingerprint()).describedAs("a second start changes nothing").isEqualTo(before)
            assertThat(db.count("databasechangelog")).isEqualTo(recorded)
        }
    }

    @Test
    fun `a database that has the tables already only records the schema and the reference data`() {
        databases.onNewDatabase { db ->
            update(db)
            db.execute("INSERT INTO organizations (id, slug, name, status) VALUES ('${UUID.randomUUID()}', 'acme', 'Acme', 'ACTIVE')")
            db.execute("DELETE FROM databasechangelog")
            val before = db.fingerprint()

            update(db)

            assertThat(db.column("SELECT id || ' ' || exectype FROM databasechangelog WHERE id IN $OWN ORDER BY orderexecuted"))
                .containsExactly("001-schema MARK_RAN", "002-reference-data MARK_RAN")
            assertThat(db.fingerprint()).describedAs("no row of the roles, the settings or the organizations is touched").isEqualTo(before)
        }
    }

    /** An installation from before the demo account's role gets it once, and a second start adds nothing. */
    @Test
    fun `an installation without the demo role gets it once`() {
        databases.onNewDatabase { db ->
            update(db)
            db.execute("DELETE FROM roles WHERE name = 'DEMO'")
            db.execute("DELETE FROM databasechangelog WHERE id = '003-demo-role'")

            update(db)

            assertThat(db.column("SELECT name || ' ' || scope FROM roles WHERE name = 'DEMO'")).containsExactly("DEMO PLATFORM")
            assertThat(db.column("SELECT exectype FROM databasechangelog WHERE id = '003-demo-role'")).containsExactly("EXECUTED")
            val before = db.fingerprint()
            update(db)
            assertThat(db.fingerprint()).isEqualTo(before)
        }
    }

    /**
     * An installation whose Figma sections name no queue ceiling: each of them, on any level, and the template's get one of ten
     * minutes, once, their text otherwise as it was; a section with a ceiling of its own keeps it; run again, nothing changes.
     */
    @Test
    fun `an installation's Figma sections get a queue ceiling once, and one already set is kept`() {
        databases.onNewDatabase { db ->
            update(db)
            val acme = UUID.randomUUID()
            val globex = UUID.randomUUID()
            val web = UUID.randomUUID()
            db.execute(
                "INSERT INTO organizations (id, slug, name, status) VALUES ('$acme', 'acme', 'Acme', 'ACTIVE'), ('$globex', 'globex', 'Globex', 'ACTIVE')",
            )
            db.execute("INSERT INTO projects (id, org_id, key, name, storage_key) VALUES ('$web', '$acme', 'web', 'Web', 'acme-web')")
            val figma = ExampleSources.values.getValue(SourceSettingKeys.FIGMA)
            val own = figma.replace(PACE_END, "$PACE_END,\"maxQueueWaitMs\":300000")
            db.execute(figmaRow(figma, org = null, project = null))
            db.execute(figmaRow(figma, org = acme, project = null))
            db.execute(figmaRow(figma, org = acme, project = web))
            db.execute(figmaRow(own, org = globex, project = null))
            val template = BaselineReferenceData.value(TEMPLATE)
            assertThat(template).describedAs("the template seeds the example's Figma section").contains(figma)
            db.execute("UPDATE settings SET value = '${template.replace("'", "''")}' WHERE key = '$TEMPLATE'")
            db.execute("DELETE FROM databasechangelog WHERE id LIKE '013-%'")

            update(db)

            val ceiled = figma.replace(PACE_END, "$PACE_END,\"maxQueueWaitMs\":600000")
            assertThat(db.column("SELECT value FROM settings WHERE key = 'sources.figma' AND (org_id IS NULL OR org_id = '$acme')"))
                .describedAs("the platform's, an organization's and a project's")
                .containsExactly(ceiled, ceiled, ceiled)
            assertThat(db.column("SELECT value FROM settings WHERE key = 'sources.figma' AND org_id = '$globex'")).containsExactly(own)
            assertThat(db.column("SELECT value FROM settings WHERE key = '$TEMPLATE'")).containsExactly(template.replace(figma, ceiled))
            val before = db.fingerprint()
            db.execute("DELETE FROM databasechangelog WHERE id LIKE '013-%'")
            update(db)
            assertThat(db.fingerprint()).describedAs("run again, it changes nothing").isEqualTo(before)
        }
    }

    /**
     * The files a pull request's growth leaves out came from a list in the code: every organization of an installation gets
     * that list as its own row — one that set its own keeps it — and so does the template new organizations start from, its
     * text otherwise as it was; run again, nothing changes.
     */
    @Test
    fun `an installation's organizations and template get the files a pull request's growth leaves out, once`() {
        databases.onNewDatabase { db ->
            update(db)
            val acme = UUID.randomUUID()
            val globex = UUID.randomUUID()
            db.execute(
                "INSERT INTO organizations (id, slug, name, status) VALUES ('$acme', 'acme', 'Acme', 'ACTIVE'), ('$globex', 'globex', 'Globex', 'ACTIVE')",
            )
            db.execute(
                "INSERT INTO settings (key, value, category, encrypted, org_id) VALUES ('$UNCOUNTED', '[\"*.lock\"]', 'DELIVERY_SETTING', false, '$globex')",
            )
            val template = BaselineReferenceData.value(TEMPLATE)
            db.execute("UPDATE settings SET value = '${template.replace("'", "''")}' WHERE key = '$TEMPLATE'")
            db.execute("DELETE FROM databasechangelog WHERE id LIKE '015-pr-growth-uncounted-paths%'")

            update(db)

            val acmes = db.column("SELECT value FROM settings WHERE key = '$UNCOUNTED' AND org_id = '$acme' AND project_id IS NULL")
            val patterns = ObjectMapper().readValue(acmes.single(), Array<String>::class.java).toList()
            assertThat(CountedFiles(patterns).of(CODE_LIST_LEFT_OUT + COUNTED)).describedAs("what the code's list left out").isEqualTo(COUNTED)
            assertThat(db.column("SELECT value FROM settings WHERE key = '$UNCOUNTED' AND org_id = '$globex'")).containsExactly("[\"*.lock\"]")
            val templated = db.column("SELECT value FROM settings WHERE key = '$TEMPLATE'").single()
            assertThat(templated).startsWith(template.removeSuffix("}"))
            assertThat(ObjectMapper().readTree(templated)[UNCOUNTED]).isEqualTo(ObjectMapper().readTree(acmes.single()))
            val before = db.fingerprint()
            db.execute("DELETE FROM databasechangelog WHERE id LIKE '015-pr-growth-uncounted-paths%'")
            update(db)
            assertThat(db.fingerprint()).describedAs("run again, it changes nothing").isEqualTo(before)
        }
    }

    /** A row of `sources.figma` holding [value], on the level [org] and [project] name (the platform's for neither). */
    private fun figmaRow(
        value: String,
        org: UUID?,
        project: UUID?,
    ): String =
        "INSERT INTO settings (key, value, category, encrypted, org_id, project_id) VALUES ('sources.figma', '$value', 'DELIVERY_SETTING', false, " +
            "${org?.let { "'$it'" } ?: "NULL"}, ${project?.let { "'$it'" } ?: "NULL"})"

    /**
     * An installation in use recorded the schema and the reference data before they took in later changes: every checksum
     * the change log keeps as valid is accepted, nothing runs again, and its rows — its sign-up mode among them — stay.
     */
    @Test
    fun `an installation that recorded the earlier schema and reference data starts with nothing run again`() {
        val earlier = earlierChecksums()
        assertThat(earlier.keys).containsExactly("001-schema", "002-reference-data")
        for ((id, sums) in earlier) {
            for (sum in sums) {
                databases.onNewDatabase { db ->
                    update(db)
                    db.execute("UPDATE settings SET value = 'CLOSED' WHERE key = 'platform.signup-mode'")
                    db.execute(
                        "INSERT INTO users (email, password, enabled, auth_provider, email_verified_at) " +
                            "VALUES ('admin@example.com', 'x', true, 'LOCAL', now())",
                    )
                    db.execute("UPDATE databasechangelog SET exectype = 'MARK_RAN' WHERE id IN $OWN")
                    db.execute("UPDATE databasechangelog SET md5sum = '$sum' WHERE id = '$id'")
                    val before = db.fingerprint()
                    val recorded = db.column("SELECT id || ' ' || exectype || ' ' || orderexecuted FROM databasechangelog ORDER BY 1")

                    update(db)

                    assertThat(db.column("SELECT id || ' ' || exectype || ' ' || orderexecuted FROM databasechangelog ORDER BY 1"))
                        .describedAs("$id recorded as $sum")
                        .isEqualTo(recorded)
                    assertThat(db.fingerprint()).isEqualTo(before)
                    assertThat(db.column("SELECT value FROM settings WHERE key = 'platform.signup-mode'")).containsExactly("CLOSED")
                }
            }
        }
    }

    /** The checksums the change log keeps as valid for each of its change sets, by id. */
    private fun earlierChecksums(): Map<String, List<String>> {
        val log = javaClass.classLoader.getResource(ChangelogDatabases.CHANGE_LOG)!!.readText()
        return Regex("""<changeSet id="([^"]+)"[^>]*>(.*?)</changeSet>""", RegexOption.DOT_MATCHES_ALL)
            .findAll(log)
            .associate { set ->
                set.groupValues[1] to
                    Regex("<validCheckSum>([^<]+)</validCheckSum>").findAll(set.groupValues[2]).map { it.groupValues[1] }.toList()
            }.filterValues { it.isNotEmpty() }
    }

    /** Every row of the roles, the settings and the organizations, as one text: equal while none of them is touched. */
    private fun Connection.fingerprint(): List<String> =
        column("SELECT 'role ' || id || name || scope || updated_at FROM roles ORDER BY 1") +
            column("SELECT 'setting ' || id || key || value || updated_at FROM settings ORDER BY 1") +
            column("SELECT 'organization ' || id || slug || updated_at FROM organizations ORDER BY 1")

    private companion object {
        /** The ids of the schema's and the reference data's change sets, as an SQL list. */
        const val OWN = "('001-schema', '002-reference-data')"

        /** The settings a new organization starts with. */
        const val TEMPLATE = "platform.new-organization-settings"

        /** The files a pull request's growth leaves out. */
        const val UNCOUNTED = DeliverySettingKeys.PR_GROWTH_UNCOUNTED_PATHS

        /** Files of each kind the list in the code left out: lock files, generated code, snapshots, migrations. */
        val CODE_LIST_LEFT_OUT =
            listOf(
                "web/package-lock.json",
                "web/npm-shrinkwrap.json",
                "web/pnpm-lock.yaml",
                "web/bun.lockb",
                "yarn.lock",
                "Gemfile.lock",
                "gradle.lockfile",
                "api/go.sum",
                "web/src/api.generated.ts",
                "web/src/api.generated.js",
                "src/Api.generated.kt",
                "app/lib/memo.g.dart",
                "api/memo.pb.go",
                "py/memo_pb2.py",
                "web/src/Memo.test.tsx.snap",
                "web/src/generated/client.ts",
                "web/src/__generated__/graphql.ts",
                "web/src/__snapshots__/Memo.ts",
                "api/migrations/001.sql",
                "src/migration/V2.sql",
                "service/src/main/resources/db/changelog/changes/020-memo.xml",
                "app/db/migrate/20261208_add_memo.rb",
                "db/liquibase/memo.xml",
                "db/flyway/V1.sql",
                "py/alembic/versions/abc.py",
            )

        /** Files the list in the code counted. */
        val COUNTED = listOf("src/main/kotlin/Refund.kt", "web/src/Memo.tsx")

        /** The last of a Figma section's pace, as a save writes it. */
        const val PACE_END = "\"defaultRetryWaitMs\":30000"

        val databases = ChangelogDatabases()

        @JvmStatic
        @BeforeAll
        fun start() = databases.start()

        @JvmStatic
        @AfterAll
        fun stop() = databases.stop()
    }
}
