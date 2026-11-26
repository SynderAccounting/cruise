package com.synder.cruise.delivery.process

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.tenancy.Tenant
import java.io.File
import java.nio.file.Files
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

/**
 * A project's runs get a home, caches and a temporary directory of the project's own; the seed project's keep the
 * server's HOME and caches, as before.
 */
class ProjectHomeTest {
    @TempDir lateinit var base: File

    private val settings = mock(DeliverySettingsResolver::class.java)

    private val acmeRoot get() = File(base, ".projects/acme-web")

    private fun home(storageKey: String): ProjectHome {
        val root = if (storageKey.isEmpty()) base else File(base, ".projects/$storageKey")
        `when`(settings.getString(DeliverySettingKeys.REPOS_BASE_PATH, "/opt/repos")).thenReturn(root.path)
        val tenant = Tenant(UUID.randomUUID(), UUID.randomUUID(), storageKey)
        return ProjectHome(settings) { tenant }
    }

    @Test
    fun `a project's run gets its home, XDG directories, npm cache, Maven repository, Gradle home and temporary directory`() {
        val environment = mutableMapOf("HOME" to "/home/server", "MAVEN_OPTS" to "-Xmx1g", "PATH" to "/usr/bin")
        val temp = File(acmeRoot, ".tmp/run")

        home("acme-web").apply(environment, temp, exportTemp = true)

        val own = File(acmeRoot, ".home").absolutePath
        assertThat(environment).containsAllEntriesOf(
            mapOf(
                "HOME" to own,
                "XDG_CONFIG_HOME" to "$own/.config",
                "XDG_CACHE_HOME" to "$own/.cache",
                "XDG_DATA_HOME" to "$own/.local/share",
                "XDG_STATE_HOME" to "$own/.local/state",
                "npm_config_cache" to "$own/.npm",
                "MAVEN_OPTS" to "-Xmx1g -Dmaven.repo.local=$own/.m2/repository",
                "GRADLE_USER_HOME" to File(acmeRoot, ".gradle").absolutePath,
                "TMPDIR" to temp.absolutePath,
                "PATH" to "/usr/bin",
            ),
        )
        assertThat(File(acmeRoot, ".home")).describedAs("made by the run when missing").isDirectory()
    }

    @Test
    fun `the seed project keeps the server's HOME and caches, its Gradle home is the one its builds used, no TMPDIR outside the sandbox`() {
        val environment = mutableMapOf("HOME" to base.absolutePath, "PATH" to "/usr/bin")

        home("").apply(environment, temp = null, exportTemp = false)

        assertThat(environment).isEqualTo(
            mapOf("HOME" to base.absolutePath, "PATH" to "/usr/bin", "GRADLE_USER_HOME" to File(base, ".gradle").absolutePath),
        )
        assertThat(File(base, ".home")).doesNotExist()
        assertThat(home("").ensure()).isNull()
    }

    @Test
    fun `a run's temporary directory is its own, and goes with everything in it - never through a link`() {
        val outside = File(base, "outside").apply { mkdirs() }
        val kept = File(outside, "kept.txt").apply { writeText("not the run's") }
        val projectHome = home("acme-web")

        val first = projectHome.openTemp()
        val second = projectHome.openTemp()
        File(first, "build.log").writeText("x")
        Files.createSymbolicLink(File(first, "link").toPath(), outside.toPath())
        ProjectHome.deleteTree(first, acmeRoot)

        assertThat(first.parentFile).isEqualTo(File(acmeRoot, ".tmp"))
        assertThat(first.name).describedAs("a short run id, for socket paths").matches("[0-9a-f]{12}")
        assertThat(second).isNotEqualTo(first).isDirectory()
        assertThat(first).doesNotExist()
        assertThat(kept).describedAs("a link is deleted as itself").hasContent("not the run's")
    }
}
