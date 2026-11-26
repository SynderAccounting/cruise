package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.integration.CredentialResolver
import java.io.File
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

class SessionWorkspaceManagerIgnoreTest {
    private val settings: DeliverySettingsResolver = mock(DeliverySettingsResolver::class.java)
    private val manager =
        SessionWorkspaceManager(
            settings,
            mock(GitExecutor::class.java),
            mock(CredentialResolver::class.java),
            mock(NodeModulesProvisioner::class.java),
        )

    @TempDir lateinit var repos: File

    @Test
    fun `an entry is added to the clone's exclude file exactly once`() {
        `when`(settings.getString(anyString(), anyString())).thenReturn(repos.absolutePath)
        `when`(settings.getString(DeliverySettingKeys.REPOS_BASE_PATH, "/opt/repos")).thenReturn(repos.absolutePath)
        File(repos, "backend/.git/info").mkdirs()

        manager.ignoreLocally("backend", "docs/CRUISE-1/")
        manager.ignoreLocally("backend", "docs/CRUISE-1/")

        val exclude = File(repos, "backend/.git/info/exclude").readText()
        assertThat(exclude.lines().filter { it.trim() == "docs/CRUISE-1/" }).hasSize(1)
    }

    @Test
    fun `a clone that is not there is not an error`() {
        `when`(settings.getString(anyString(), anyString())).thenReturn(repos.absolutePath)
        `when`(settings.getString(DeliverySettingKeys.REPOS_BASE_PATH, "/opt/repos")).thenReturn(repos.absolutePath)

        manager.ignoreLocally("missing-repo", "docs/CRUISE-1/")

        assertThat(File(repos, "missing-repo").exists()).isFalse()
    }

    @Test
    fun `an entry is removed from the clone's exclude file, and only that entry`() {
        stubBase()
        File(repos, "backend/.git/info").mkdirs()
        manager.ignoreLocally("backend", "CLAUDE.md")
        manager.ignoreLocally("backend", "docs/CRUISE-1/")

        manager.stopIgnoringLocally("backend", "docs/CRUISE-1/")

        val lines = File(repos, "backend/.git/info/exclude").readLines()
        assertThat(lines).contains("CLAUDE.md").doesNotContain("docs/CRUISE-1/")
        // Replaced by a rename, not rewritten in place — and nothing of the replacement is left beside it.
        assertThat(File(repos, "backend/.git/info").list()).containsExactly("exclude")
    }

    @Test
    fun `lifting an entry that is not there, or from a clone with no exclude file, is not an error`() {
        stubBase()
        File(repos, "backend/.git/info").mkdirs()

        manager.stopIgnoringLocally("backend", "docs/CRUISE-1/")
        manager.stopIgnoringLocally("missing-repo", "docs/CRUISE-1/")

        assertThat(File(repos, "backend/.git/info/exclude")).doesNotExist()
        assertThat(File(repos, "missing-repo")).doesNotExist()
    }

    @Test
    fun `the documents switch excludes a key's directory, and lifts the exclusion again`() {
        stubBase()
        File(repos, "backend/.git/info").mkdirs()
        val exclude = File(repos, "backend/.git/info/exclude")

        manager.excludeDocuments("backend", "ACME-2", excluded = true)
        assertThat(exclude.readLines()).contains("docs/ACME-2/")

        manager.excludeDocuments("backend", "ACME-2", excluded = false)
        assertThat(exclude.readLines()).doesNotContain("docs/ACME-2/")
    }

    /**
     * A `docs/{KEY}/` line is added at a session start and was never taken out again: one per task and per bug, for good.
     * Pruning takes out those of keys that are over, and nothing the portal did not write.
     */
    @Test
    fun `pruning drops the documents lines of keys no longer live, and only those`() {
        val clone = File(repos, "backend").apply { File(this, ".git/info").mkdirs() }
        val exclude = File(clone, ".git/info/exclude")
        exclude.writeText(
            "# git ls-files --others --exclude-from=.git/info/exclude\nCLAUDE.md\ndocs/ACME-1/\ndocs/ACME-9/\ndocs/notes/\n  docs/ACME-12/\n",
        )

        val removed = manager.pruneDocumentExclusions(clone, live = setOf("ACME-1"))

        assertThat(removed).isEqualTo(2)
        assertThat(exclude.readLines())
            .containsExactly("# git ls-files --others --exclude-from=.git/info/exclude", "CLAUDE.md", "docs/ACME-1/", "docs/notes/")
        assertThat(File(clone, ".git/info").list()).containsExactly("exclude")
    }

    @Test
    fun `pruning a clone with nothing to drop leaves its exclude file as it is`() {
        val clone = File(repos, "backend").apply { File(this, ".git/info").mkdirs() }
        val exclude = File(clone, ".git/info/exclude").apply { writeText("CLAUDE.md\ndocs/ACME-1/\n") }
        val before = exclude.lastModified()

        assertThat(manager.pruneDocumentExclusions(clone, live = setOf("ACME-1"))).isZero()
        assertThat(manager.pruneDocumentExclusions(File(repos, "missing-repo"), live = emptySet())).isZero()

        assertThat(exclude.readText()).isEqualTo("CLAUDE.md\ndocs/ACME-1/\n")
        assertThat(exclude.lastModified()).isEqualTo(before)
    }

    private fun stubBase() {
        `when`(settings.getString(anyString(), anyString())).thenReturn(repos.absolutePath)
        `when`(settings.getString(DeliverySettingKeys.REPOS_BASE_PATH, "/opt/repos")).thenReturn(repos.absolutePath)
    }
}
