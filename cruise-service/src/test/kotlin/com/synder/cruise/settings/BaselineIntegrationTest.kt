package com.synder.cruise.settings

import java.sql.Connection
import java.sql.DriverManager
import java.util.UUID
import liquibase.Scope
import liquibase.command.CommandScope
import liquibase.command.core.UpdateCommandStep
import liquibase.command.core.helpers.DbUrlConnectionArgumentsCommandStep
import liquibase.database.DatabaseFactory
import liquibase.database.jvm.JdbcConnection
import liquibase.resource.ClassLoaderResourceAccessor
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.testcontainers.containers.PostgreSQLContainer

/**
 * The change log on databases of its own, with no test data: a new database gets the schema and the reference data and
 * nothing of anybody's; a database that has the tables already only records them, with not a row touched; and one that
 * recorded them before they took in later changes starts with nothing run again.
 */
@Tag("integration")
class BaselineIntegrationTest {
    @Test
    fun `a new database gets the schema and the reference data, and nothing of anybody's`() {
        onNewDatabase { db ->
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
        onNewDatabase { db ->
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
        onNewDatabase { db ->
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
     * An installation in use recorded the schema and the reference data before they took in later changes: every checksum
     * the change log keeps as valid is accepted, nothing runs again, and its rows — its sign-up mode among them — stay.
     */
    @Test
    fun `an installation that recorded the earlier schema and reference data starts with nothing run again`() {
        val earlier = earlierChecksums()
        assertThat(earlier.keys).containsExactly("001-schema", "002-reference-data")
        for ((id, sums) in earlier) {
            for (sum in sums) {
                onNewDatabase { db ->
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
        val log = javaClass.classLoader.getResource(CHANGE_LOG)!!.readText()
        return Regex("""<changeSet id="([^"]+)"[^>]*>(.*?)</changeSet>""", RegexOption.DOT_MATCHES_ALL)
            .findAll(log)
            .associate { set ->
                set.groupValues[1] to
                    Regex("<validCheckSum>([^<]+)</validCheckSum>").findAll(set.groupValues[2]).map { it.groupValues[1] }.toList()
            }.filterValues { it.isNotEmpty() }
    }

    /** Liquibase's update with the portal's change log, as the portal runs it at its start. */
    private fun update(connection: Connection) {
        val database = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(JdbcConnection(connection))
        try {
            Scope.child(mapOf(Scope.Attr.resourceAccessor.name to ClassLoaderResourceAccessor())) {
                CommandScope(*UpdateCommandStep.COMMAND_NAME)
                    .addArgumentValue(DbUrlConnectionArgumentsCommandStep.DATABASE_ARG, database)
                    .addArgumentValue(UpdateCommandStep.CHANGELOG_FILE_ARG, CHANGE_LOG)
                    .execute()
            }
        } finally {
            // Liquibase leaves its connection in a transaction of its own.
            if (!connection.autoCommit) {
                connection.rollback()
                connection.autoCommit = true
            }
        }
    }

    /** Every row of the roles, the settings and the organizations, as one text: equal while none of them is touched. */
    private fun Connection.fingerprint(): List<String> =
        column("SELECT 'role ' || id || name || scope || updated_at FROM roles ORDER BY 1") +
            column("SELECT 'setting ' || id || key || value || updated_at FROM settings ORDER BY 1") +
            column("SELECT 'organization ' || id || slug || updated_at FROM organizations ORDER BY 1")

    private fun Connection.column(sql: String): List<String> =
        createStatement().use { statement ->
            statement.executeQuery(sql).use { rows -> generateSequence { if (rows.next()) rows.getString(1) else null }.toList() }
        }

    private fun Connection.count(from: String): Int = column("SELECT count(*) FROM $from").single().toInt()

    private fun Connection.execute(sql: String) {
        createStatement().use { it.execute(sql) }
    }

    /** [block] on a connection to an empty database of its own in the tests' PostgreSQL. */
    private fun onNewDatabase(block: (Connection) -> Unit) {
        val name = "baseline_${UUID.randomUUID().toString().take(8)}"
        connect(postgres.databaseName).use { it.execute("CREATE DATABASE $name") }
        connect(name).use(block)
    }

    private fun connect(database: String): Connection =
        DriverManager.getConnection(postgres.jdbcUrl.replace("/${postgres.databaseName}", "/$database"), postgres.username, postgres.password)

    private companion object {
        const val CHANGE_LOG = "db/changelog/db.changelog-master.xml"

        /** The ids of the schema's and the reference data's change sets, as an SQL list. */
        const val OWN = "('001-schema', '002-reference-data')"

        val postgres = PostgreSQLContainer("postgres:18.3-alpine")

        @JvmStatic
        @BeforeAll
        fun start() = postgres.start()

        @JvmStatic
        @AfterAll
        fun stop() = postgres.stop()
    }
}
