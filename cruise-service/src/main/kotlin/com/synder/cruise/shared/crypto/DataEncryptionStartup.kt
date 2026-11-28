package com.synder.cruise.shared.crypto

import com.synder.cruise.shared.crypto.service.EncryptionService
import com.synder.cruise.shared.crypto.service.KEY_VARIABLE
import com.synder.cruise.shared.crypto.service.StoredSecretUnreadable
import java.sql.Connection
import java.util.UUID
import javax.sql.DataSource
import mu.KotlinLogging
import org.springframework.beans.factory.InitializingBean
import org.springframework.context.annotation.DependsOn
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.datasource.SingleConnectionDataSource
import org.springframework.stereotype.Component

private val logger = KotlinLogging.logger {}

/**
 * Checks every stored secret before anything can read one: the readers of secrets are made after this bean (`@DependsOn`),
 * and this bean after Liquibase. Every non-blank encrypted settings value, on every level, and every user's GitHub token
 * per project must be in the v2 format and open with `DATA_ENCRYPTION_KEY`; one that is not stops the start, naming its
 * place, never its value. Nothing is written.
 */
@Component(DataEncryptionStartup.BEAN)
@DependsOn("liquibase")
class DataEncryptionStartup(
    private val dataSource: DataSource,
    private val encryptionService: EncryptionService,
) : InitializingBean {
    override fun afterPropertiesSet() {
        val line = dataSource.connection.use(::start)
        logger.info { line }
    }

    /** The checks on [connection]; answers the log line. */
    internal fun start(connection: Connection): String {
        val jdbc = JdbcTemplate(SingleConnectionDataSource(connection, true))
        val secrets = (settings(jdbc) + projectTokens(jdbc)).filter { it.value.isNotBlank() }
        val notV2 = secrets.filterNot { EncryptionService.isV2(it.value) }.map { it.where }
        check(notV2.isEmpty()) {
            "Data encryption: ${notV2.size} of the ${secrets.size} stored secrets are not in the v2 format " +
                "(${named(notV2)}) - re-enter these secrets (clear them in the database, then set them again in the portal), " +
                "or restore a backup whose secrets are all in the v2 format"
        }
        val unopened = secrets.filterNot(::opens).map { it.where }
        check(unopened.isEmpty()) {
            "Data encryption: $KEY_VARIABLE does not open ${unopened.size} of the ${secrets.size} stored secrets " +
                "(${named(unopened)}) - it is not the key they were encrypted with; put the right key back"
        }
        return if (secrets.isEmpty()) {
            "Data encryption: no secrets stored yet"
        } else {
            "Data encryption: all ${secrets.size} stored secrets open with $KEY_VARIABLE"
        }
    }

    private fun named(places: List<String>): String = places.take(SHOWN_PLACES).joinToString(", ") + if (places.size > SHOWN_PLACES) ", ..." else ""

    private fun opens(secret: StoredSecret): Boolean =
        try {
            encryptionService.decrypt(secret.value) { secret.where }
            true
        } catch (_: StoredSecretUnreadable) {
            false
        }

    private fun settings(jdbc: JdbcTemplate): List<StoredSecret> =
        jdbc.query("SELECT key, value, org_id, project_id FROM settings WHERE encrypted ORDER BY id") { rs, _ ->
            StoredSecret(
                where =
                    SecretPlaces.setting(
                        rs.getString("key"),
                        rs.getObject("org_id", UUID::class.java),
                        rs.getObject("project_id", UUID::class.java),
                    ),
                value = rs.getString("value"),
            )
        }

    private fun projectTokens(jdbc: JdbcTemplate): List<StoredSecret> =
        jdbc.query("SELECT user_id, project_id, github_token FROM user_project_tokens ORDER BY id") { rs, _ ->
            StoredSecret(
                where = SecretPlaces.userProjectToken(rs.getObject("user_id", UUID::class.java), rs.getObject("project_id", UUID::class.java)),
                value = rs.getString("github_token"),
            )
        }

    private class StoredSecret(
        val where: String,
        val value: String,
    )

    companion object {
        /** The bean's name, for the readers of secrets that must be made after it (`@DependsOn`). */
        const val BEAN = "dataEncryptionStartup"

        /** How many places a refusal names. */
        private const val SHOWN_PLACES = 3
    }
}
