package com.synder.cruise.delivery.process

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.config.SessionSandboxSetting
import java.io.File
import java.nio.file.Files
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

/** What the self-check finds — never assumes — and how it says it. */
class SandboxSelfCheckTest {
    @TempDir lateinit var dir: File

    @Test
    fun `tools outside the system are shown read-only, never the homes, the portal's jar, the base or what holds it`() {
        val base = File("/home/cruise/repos")
        val (tools, notMounted) =
            SandboxSelfCheck.selectTools(
                listOf(
                    File("/usr/lib/jvm/java-25-amazon-corretto"),
                    File("/opt/node/bin"),
                    File("/opt/node"),
                    File("/opt/node/lib/node_modules"),
                    File("/home/cruise/.local/bin"),
                    File("/home/cruise/repos/.local/bin"),
                    File("/root/.npm-global/bin"),
                    File("/app"),
                    File("/"),
                    File("/home"),
                    File("/tmp/tools"),
                ),
                system = listOf("/usr", "/lib", "/bin", "/sbin", "/etc"),
                base = base,
            )

        assertThat(tools).containsExactly(File("/opt/node"))
        assertThat(notMounted).isEqualTo(
            linkedMapOf(
                "/home/cruise/.local/bin" to "under /home",
                "/home/cruise/repos/.local/bin" to "inside the repositories' base",
                "/root/.npm-global/bin" to "under /root",
                "/app" to "under /app",
                "/" to "the whole file system",
                "/home" to "holds the repositories' base",
                "/tmp/tools" to "under /tmp",
            ),
        )
    }

    @Test
    fun `the system's directories are found as the image has them - a directory, a link, or nothing`() {
        File(dir, "usr/bin").mkdirs()
        File(dir, "etc").mkdirs()
        Files.createSymbolicLink(File(dir, "bin").toPath(), File("usr/bin").toPath())

        val found = SandboxSelfCheck.systemPaths(listOf("usr", "bin", "etc", "lib64").map { File(dir, it).path })

        assertThat(found).containsExactly(
            SystemPath.Directory(File(dir, "usr").path),
            SystemPath.Link(File(dir, "bin").path, "usr/bin"),
            SystemPath.Directory(File(dir, "etc").path),
        )
    }

    @Test
    fun `a binary is found on PATH, or where it is named, or not at all`() {
        val bin = File(dir, "bin").apply { mkdirs() }
        val tool = File(bin, "claude").apply { writeText("#!/bin/sh\n") }.apply { setExecutable(true) }
        File(bin, "plain").writeText("not executable")

        assertThat(SandboxSelfCheck.which("claude", "/nowhere:${bin.path}")).isEqualTo(tool)
        assertThat(SandboxSelfCheck.which(tool.path, "")).isEqualTo(tool)
        assertThat(SandboxSelfCheck.which("plain", bin.path)).isNull()
        assertThat(SandboxSelfCheck.which("bwrap", "/nowhere")).isNull()
    }

    @Test
    fun `the self-check's line says what it found, and what the setting makes of it`() {
        val available =
            SandboxStatus(
                available = true,
                reason = null,
                bwrap = "/usr/bin/bwrap",
                version = "bubblewrap 0.12.0",
                system = listOf(SystemPath.Directory("/usr"), SystemPath.Link("/bin", "usr/bin")),
                tools = listOf(File("/opt/node")),
                notMounted = mapOf("/home/x/.local/bin" to "under /home"),
            )
        val broken = SandboxStatus(available = false, reason = "bwrap: setting up uid map: Permission denied (exit code 1)")

        assertThat(available.line(enabled = false)).isEqualTo(
            "Session sandbox: available — bubblewrap 0.12.0 at /usr/bin/bwrap; read-only: /usr /bin->usr/bin; tools: /opt/node; " +
                "not mounted: /home/x/.local/bin (under /home); nested user namespaces: allowed (not checked); delivery.session-sandbox is off",
        )
        assertThat(broken.line(enabled = true)).isEqualTo(
            "Session sandbox: not available: bwrap: setting up uid map: Permission denied (exit code 1); delivery.session-sandbox is " +
                "on — every agent run is refused until it is fixed or the setting is off",
        )
    }

    /** Where bwrap is not installed — a developer's Mac, this test run most likely — the check says so and does not throw. */
    @Test
    fun `the check never throws, and says why when no sandbox runs`() {
        val settings = mock(DeliverySettingsResolver::class.java)
        `when`(settings.getString(anyString(), anyString())).thenAnswer { it.getArgument(1) }
        `when`(settings.reposBase(anyString())).thenReturn(dir.path)

        val status = SandboxSelfCheck(settings).check()

        if (!status.available) assertThat(status.reason).isNotBlank()
        assertThat(SandboxSelfCheck(settings).status().checkedAt).isNotNull()
    }

    @Test
    fun `the setting takes off or on, in any case, and refuses anything else`() {
        val setting = SessionSandboxSetting()

        assertThat(setting.validate(DeliverySettingKeys.SESSION_SANDBOX, " ON ")).isEqualTo("on")
        assertThat(setting.validate(DeliverySettingKeys.SESSION_SANDBOX, "Off")).isEqualTo("off")
        assertThat(setting.validate(DeliverySettingKeys.SESSION_SANDBOX, "")).isEqualTo("")
        assertThat(setting.validate(DeliverySettingKeys.MAX_TURNS_PER_PHASE, "anything")).isEqualTo("anything")
        assertThatThrownBy { setting.validate(DeliverySettingKeys.SESSION_SANDBOX, "true") }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessage("delivery.session-sandbox is off or on — not \"true\"")
        val settings = mock(DeliverySettingsResolver::class.java)
        for ((stored, on) in listOf("on" to true, "ON" to true, "off" to false, "" to false, "yes" to false)) {
            `when`(settings.getString(DeliverySettingKeys.SESSION_SANDBOX, "off")).thenReturn(stored)
            assertThat(SessionSandboxSetting.isOn(settings)).describedAs(stored).isEqualTo(on)
        }
    }
}
