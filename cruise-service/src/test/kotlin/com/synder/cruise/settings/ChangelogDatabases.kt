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
import org.testcontainers.containers.PostgreSQLContainer

/**
 * Databases of their own in one PostgreSQL, for the tests of the portal's change log: each starts empty, with none of the
 * tests' data, and [update] runs the change log on it as the portal does at its start. [start] before the first test,
 * [stop] after the last.
 */
class ChangelogDatabases {
    private val postgres = PostgreSQLContainer("postgres:18.3-alpine")

    fun start() = postgres.start()

    fun stop() = postgres.stop()

    /** [block] on a connection to an empty database of its own. */
    fun onNewDatabase(block: (Connection) -> Unit) {
        val name = "baseline_${UUID.randomUUID().toString().take(8)}"
        connect(postgres.databaseName).use { it.execute("CREATE DATABASE $name") }
        connect(name).use(block)
    }

    private fun connect(database: String): Connection =
        DriverManager.getConnection(postgres.jdbcUrl.replace("/${postgres.databaseName}", "/$database"), postgres.username, postgres.password)

    companion object {
        const val CHANGE_LOG = "db/changelog/db.changelog-master.xml"

        /** Liquibase's update with the portal's change log, as the portal runs it at its start. */
        fun update(connection: Connection) {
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
    }
}

/** The first column of [sql]'s rows, as text. */
fun Connection.column(sql: String): List<String> =
    createStatement().use { statement ->
        statement.executeQuery(sql).use { rows -> generateSequence { if (rows.next()) rows.getString(1) else null }.toList() }
    }

/** How many rows [from] — a table, with a condition or not — holds. */
fun Connection.count(from: String): Int = column("SELECT count(*) FROM $from").single().toInt()

fun Connection.execute(sql: String) {
    createStatement().use { it.execute(sql) }
}
