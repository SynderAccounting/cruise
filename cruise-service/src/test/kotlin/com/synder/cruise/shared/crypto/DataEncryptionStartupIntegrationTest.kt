package com.synder.cruise.shared.crypto

import com.synder.cruise.shared.crypto.service.EncryptionService
import java.sql.Connection
import java.util.Base64
import java.util.UUID
import javax.sql.DataSource
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.datasource.SingleConnectionDataSource
import org.springframework.test.context.ActiveProfiles

/**
 * The data key's startup check on a real Postgres. Each test runs on copies of `settings` and `user_project_tokens` in a
 * schema of its own, dropped afterwards: the check reads every secret of the tables it sees, and the shared ones belong to
 * the other tests.
 *
 * Every non-blank secret, on every level and every person's token, must be `v2` and open with the key; one in another
 * format or under another key stops the start, naming places, never values. The check writes nothing.
 */
@SpringBootTest(properties = ["spring.quartz.auto-startup=false"])
@ActiveProfiles("test")
@Tag("integration")
class DataEncryptionStartupIntegrationTest {
    @Autowired lateinit var dataSource: DataSource

    @Autowired lateinit var context: ConfigurableApplicationContext

    @Autowired lateinit var encryptionService: EncryptionService

    private val v2 = testEncryption()
    private val wrongKey = EncryptionService(OTHER_TEST_DATA_KEY)

    private val orgId = UUID.randomUUID()
    private val projectId = UUID.randomUUID()
    private val otherProjectId = UUID.randomUUID()

    @Test
    fun `the portal's readers of secrets are made after the check, the check after Liquibase - and the tests' key is the one set`() {
        val beans = context.beanFactory

        assertThat(beans.getDependenciesForBean("settingsService")).contains(DataEncryptionStartup.BEAN)
        assertThat(beans.getDependenciesForBean("userTokenService")).contains(DataEncryptionStartup.BEAN)
        assertThat(beans.getDependenciesForBean(DataEncryptionStartup.BEAN)).contains("liquibase")
        assertThat(v2.decrypt(encryptionService.encrypt("ghp_x")) { "test" }).isEqualTo("ghp_x")
    }

    @Test
    fun `every secret opens - on every level and every person's token - and nothing is written`() {
        withScratchTables { connection, jdbc ->
            seedSecrets(jdbc)
            val before = snapshot(jdbc)

            assertThat(DataEncryptionStartup(dataSource, v2).start(connection))
                .isEqualTo("Data encryption: all 7 stored secrets open with DATA_ENCRYPTION_KEY")
            assertThat(snapshot(jdbc)).isEqualTo(before)
        }
    }

    @Test
    fun `no secrets, or only blank ones, start with nothing to check`() {
        withScratchTables { connection, jdbc ->
            assertThat(DataEncryptionStartup(dataSource, v2).start(connection)).isEqualTo("Data encryption: no secrets stored yet")

            insertSetting(jdbc, "CIRCLECI_TOKEN", "", encrypted = true, orgId = orgId)
            insertSetting(jdbc, "FIGMA_TOKEN", "  ", encrypted = true, orgId = orgId, projectId = projectId)
            insertSetting(jdbc, "delivery.plain", "not-v2-and-not-a-secret", encrypted = false, orgId = orgId)

            assertThat(DataEncryptionStartup(dataSource, v2).start(connection)).isEqualTo("Data encryption: no secrets stored yet")
        }
    }

    @Test
    fun `a secret not in the v2 format stops the start - a setting or a person's token - naming its place, not its value`() {
        withScratchTables { connection, jdbc ->
            seedSecrets(jdbc)
            val oldSetting = Base64.getEncoder().encodeToString("an-old-format-ciphertext-of-the-key".toByteArray())
            insertSetting(jdbc, "OPENAI_API_KEY", oldSetting, encrypted = true, orgId = orgId, projectId = projectId)
            val user = UUID.randomUUID()
            insertProjectToken(jdbc, user, "ghp_raw_user_token")
            val before = snapshot(jdbc)

            val thrown = assertThrows<IllegalStateException> { DataEncryptionStartup(dataSource, v2).start(connection) }

            assertThat(thrown.message)
                .isEqualTo(
                    "Data encryption: 2 of the 9 stored secrets are not in the v2 format (the setting OPENAI_API_KEY " +
                        "(organization $orgId, project $projectId), the GitHub token of user $user for project $projectId) - " +
                        "re-enter these secrets (clear them in the database, then set them again in the portal), or restore a " +
                        "backup whose secrets are all in the v2 format",
                ).doesNotContain(oldSetting, "ghp_raw_user_token")
            assertThat(snapshot(jdbc)).isEqualTo(before)
        }
    }

    /** A mistyped .env, another server's key: the start stops, naming how many and the first places, never a value. */
    @Test
    fun `a wrong key stops the start, naming the first three places`() {
        withScratchTables { connection, jdbc ->
            seedSecrets(jdbc)
            val before = snapshot(jdbc)

            val thrown = assertThrows<IllegalStateException> { DataEncryptionStartup(dataSource, wrongKey).start(connection) }

            assertThat(thrown.message)
                .startsWith("Data encryption: DATA_ENCRYPTION_KEY does not open 7 of the 7 stored secrets (the setting ")
                .endsWith(", ...) - it is not the key they were encrypted with; put the right key back")
                .doesNotContain("smtp-pa55", "ghp_organization", "ghp_user")
            // The first three places, the settings coming first: no more.
            val named = thrown.message!!.substringAfter("secrets (").substringBefore(") - it is not")
            assertThat(Regex("the setting ").findAll(named).count()).isEqualTo(3)
            assertThat(snapshot(jdbc)).isEqualTo(before)
        }
    }

    @Test
    fun `one secret the key does not open is enough, and the refusal names it`() {
        withScratchTables { connection, jdbc ->
            insertSetting(jdbc, "SLACK_TOKEN", v2.encrypt("xoxb-right-key"), encrypted = true, orgId = orgId)
            val user = UUID.randomUUID()
            insertProjectToken(jdbc, user, wrongKey.encrypt("ghp_other_key"))

            val thrown = assertThrows<IllegalStateException> { DataEncryptionStartup(dataSource, v2).start(connection) }

            assertThat(thrown.message).isEqualTo(
                "Data encryption: DATA_ENCRYPTION_KEY does not open 1 of the 2 stored secrets " +
                    "(the GitHub token of user $user for project $projectId) - it is not the key they were encrypted with; put the right key back",
            )
        }
    }

    /**
     * Secrets on each level, all `v2` under the tests' key: the platform's, an organization's and a project's. A person's
     * tokens for two projects, and another person's. An empty secret and a plain setting, neither of them checked.
     */
    private fun seedSecrets(jdbc: JdbcTemplate) {
        insertSetting(jdbc, "EMAIL_SMTP_PASSWORD", v2.encrypt("smtp-pa55"), encrypted = true)
        insertSetting(jdbc, "GITHUB_TOKEN", v2.encrypt("ghp_organization"), encrypted = true, orgId = orgId)
        insertSetting(jdbc, "GITHUB_TOKEN", v2.encrypt("ghp_project"), encrypted = true, orgId = orgId, projectId = projectId)
        insertSetting(jdbc, "GEMINI_API_KEY", v2.encrypt("pässwörd ✓"), encrypted = true, orgId = orgId, projectId = projectId)
        insertSetting(jdbc, "CIRCLECI_TOKEN", "", encrypted = true, orgId = orgId)
        insertSetting(jdbc, "delivery.plain", "c2VjcmV0", encrypted = false, orgId = orgId)
        val anya = UUID.randomUUID()
        insertProjectToken(jdbc, anya, v2.encrypt("ghp_user"))
        insertProjectToken(jdbc, anya, v2.encrypt("ghp_user_api"), otherProjectId)
        insertProjectToken(jdbc, UUID.randomUUID(), v2.encrypt("ghp_other_user"))
    }

    private fun insertSetting(
        jdbc: JdbcTemplate,
        key: String,
        value: String,
        encrypted: Boolean,
        orgId: UUID? = null,
        projectId: UUID? = null,
    ) {
        jdbc.update(
            "INSERT INTO settings (id, key, value, category, encrypted, org_id, project_id) VALUES (?, ?, ?, 'INTEGRATION_TOKEN', ?, ?, ?)",
            UUID.randomUUID(),
            key,
            value,
            encrypted,
            orgId,
            projectId,
        )
    }

    private fun insertProjectToken(
        jdbc: JdbcTemplate,
        userId: UUID,
        token: String,
        project: UUID = projectId,
    ) {
        jdbc.update(
            "INSERT INTO user_project_tokens (id, user_id, project_id, github_token) VALUES (?, ?, ?, ?)",
            UUID.randomUUID(),
            userId,
            project,
            token,
        )
    }

    /** Every row of both tables: settings by id (key, value, encrypted), tokens by id (value). */
    private data class Snapshot(
        val settings: Map<UUID, List<Any?>>,
        val tokens: Map<UUID, String>,
    )

    private fun snapshot(jdbc: JdbcTemplate): Snapshot =
        Snapshot(
            settings =
                jdbc
                    .query("SELECT id, key, value, encrypted FROM settings") { rs, _ ->
                        rs.getObject("id", UUID::class.java) to listOf(rs.getString("key"), rs.getString("value"), rs.getBoolean("encrypted"))
                    }.toMap(),
            tokens =
                jdbc
                    .query("SELECT id, github_token FROM user_project_tokens") { rs, _ ->
                        rs.getObject("id", UUID::class.java) to rs.getString("github_token")
                    }.toMap(),
        )

    /**
     * [block] on a connection that sees copies of `settings` and `user_project_tokens` — their columns, defaults and constraints, no rows —
     * in a schema of its own, dropped afterwards. The connection gets its own schema back before it returns to the pool.
     */
    private fun withScratchTables(block: (Connection, JdbcTemplate) -> Unit) {
        val schema = "dek_${UUID.randomUUID().toString().take(8)}"
        dataSource.connection.use { connection ->
            val shared = connection.schema
            connection.createStatement().use { statement ->
                statement.execute("CREATE SCHEMA $schema")
                statement.execute("CREATE TABLE $schema.settings (LIKE $shared.settings INCLUDING ALL)")
                statement.execute("CREATE TABLE $schema.user_project_tokens (LIKE $shared.user_project_tokens INCLUDING ALL)")
            }
            connection.schema = schema
            try {
                block(connection, JdbcTemplate(SingleConnectionDataSource(connection, true)))
            } finally {
                connection.schema = shared
                connection.createStatement().use { it.execute("DROP SCHEMA $schema CASCADE") }
            }
        }
    }
}
