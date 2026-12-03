package com.synder.cruise.settings

import com.synder.cruise.settings.ChangelogDatabases.Companion.update
import java.sql.Connection
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test

/**
 * The change log's step that makes a project's storage key required, on databases of its own: a new database refuses an
 * empty one, and a database that holds a project with an empty one stops the update there, saying why, and keeps its
 * check as it was until that project has a storage key.
 */
@Tag("integration")
class ProjectStorageKeyChangelogIntegrationTest {
    @Test
    fun `a new database refuses a project with an empty storage key`() {
        databases.onNewDatabase { db ->
            update(db)

            assertThat(db.column("SELECT exectype FROM databasechangelog WHERE id = '$TIGHTEN'")).containsExactly("EXECUTED")
            val acme = db.organization()
            assertThatThrownBy { db.project(acme, "") }.hasMessageContaining("ck_projects_storage_key")
            db.project(acme, "acme-web")
            assertThat(db.count("projects")).isEqualTo(1)
        }
    }

    /**
     * A database whose check lets an empty storage key in, and that holds a project with one: the update halts with the
     * reason, records nothing of the step and leaves the check and the project as they were. Once the project has a storage
     * key, the next start tightens the check.
     */
    @Test
    fun `a database that holds a project with an empty storage key halts the update, saying why, until it has one`() {
        databases.onNewDatabase { db ->
            update(db)
            db.execute("ALTER TABLE projects DROP CONSTRAINT ck_projects_storage_key")
            db.execute("ALTER TABLE projects ADD CONSTRAINT ck_projects_storage_key CHECK (storage_key ~ '$EMPTY_ALLOWED')")
            db.execute("DELETE FROM databasechangelog WHERE id = '$TIGHTEN'")
            val project = db.project(db.organization(), "")

            assertThatThrownBy { update(db) }
                .hasStackTraceContaining("A project has an empty storage key")
                .hasStackTraceContaining("Give that project a storage key, then start again")

            assertThat(db.count("databasechangelog WHERE id = '$TIGHTEN'")).isZero()
            assertThat(db.storageKeyCheck()).contains(EMPTY_ALLOWED)
            assertThat(db.column("SELECT storage_key FROM projects WHERE id = '$project'")).containsExactly("")

            db.execute("UPDATE projects SET storage_key = 'acme-web' WHERE id = '$project'")
            update(db)

            assertThat(db.column("SELECT exectype FROM databasechangelog WHERE id = '$TIGHTEN'")).containsExactly("EXECUTED")
            assertThat(db.storageKeyCheck()).contains("^[a-z0-9][a-z0-9-]{0,62}$").doesNotContain(EMPTY_ALLOWED)
        }
    }

    private fun Connection.storageKeyCheck(): String =
        column("SELECT pg_get_constraintdef(oid) FROM pg_constraint WHERE conname = 'ck_projects_storage_key'").single()

    /** A new organization, by its id. */
    private fun Connection.organization(): UUID =
        UUID.randomUUID().also { execute("INSERT INTO organizations (id, slug, name, status) VALUES ('$it', 'acme', 'Acme', 'ACTIVE')") }

    /** A new project of [orgId] with [storageKey], by its id. */
    private fun Connection.project(
        orgId: UUID,
        storageKey: String,
    ): String = column("INSERT INTO projects (org_id, key, name, storage_key) VALUES ('$orgId', 'web', 'Web', '$storageKey') RETURNING id").single()

    private companion object {
        const val TIGHTEN = "012-projects-storage-key-not-empty"

        /** The storage key's check as it was: a directory name, or empty. */
        const val EMPTY_ALLOWED = "^([a-z0-9][a-z0-9-]{0,62})?$"

        val databases = ChangelogDatabases()

        @JvmStatic
        @BeforeAll
        fun start() = databases.start()

        @JvmStatic
        @AfterAll
        fun stop() = databases.stop()
    }
}
