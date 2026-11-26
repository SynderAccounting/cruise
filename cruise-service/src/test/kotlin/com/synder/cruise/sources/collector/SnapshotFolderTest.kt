package com.synder.cruise.sources.collector

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import java.io.ByteArrayInputStream
import java.nio.file.Files
import java.nio.file.Path
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.mockito.Mockito

class SnapshotFolderTest {
    @TempDir lateinit var base: Path

    private val folder by lazy {
        val settings =
            Mockito.mock(DeliverySettingsResolver::class.java) { call ->
                if (call.method.name == "getString" && call.arguments[0] == DeliverySettingKeys.REPOS_BASE_PATH) base.toString() else null
            }
        SnapshotFolder(settings)
    }

    @Test
    fun `a snapshot lives beside the worktrees, in no repository`() {
        assertThat(folder.of("ACME-18510", 2)).isEqualTo(base.resolve(".sources/ACME-18510/snap-2"))
    }

    @Test
    fun `only an issue key names a task's folder`() {
        listOf("../ACME-1", "sd-1", "ACME-1/../x", "ACME", "").forEach { key ->
            assertThatThrownBy { folder.of(key, 1) }.`as`(key).isInstanceOf(IllegalArgumentException::class.java)
        }
    }

    @Test
    fun `a fresh folder holds nothing a lost collection left`() {
        val dir = folder.of("ACME-1", 1)
        Files.createDirectories(dir.resolve("attachments"))
        Files.writeString(dir.resolve("attachments/old.txt"), "left over")

        val fresh = folder.fresh("ACME-1", 1)

        assertThat(fresh).isEqualTo(dir).isEmptyDirectory()
    }

    @Test
    fun `a file is written under the snapshot, its folders made, and named by its relative path`() {
        val dir = folder.fresh("ACME-1", 1)

        val path = folder.writeText(dir, "sources/index.md", "# Sources")

        assertThat(path).isEqualTo("sources/index.md")
        assertThat(dir.resolve("sources/index.md")).hasContent("# Sources")
    }

    @Test
    fun `nothing outside the snapshot is ever read or written through it`() {
        val dir = folder.fresh("ACME-1", 1)
        Files.writeString(base.resolve("secret.txt"), "no")

        assertThat(folder.resolve(dir, "../../../secret.txt")).isNull()
        assertThat(folder.resolve(dir, base.resolve("secret.txt").toString())).isNull()
        assertThat(folder.resolve(dir, "missing.md")).isNull()
        assertThat(folder.resolve(dir, "")).isNull()
        assertThatThrownBy { folder.writeText(dir, "../escape.md", "x") }.isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test
    fun `a file of the snapshot is found by its relative path`() {
        val dir = folder.fresh("ACME-1", 1)
        folder.writeText(dir, "ticket.md", "# ACME-1")

        assertThat(folder.resolve(dir, "ticket.md")).isEqualTo(dir.resolve("ticket.md"))
        assertThat(folder.resolve(dir, "./ticket.md")).isEqualTo(dir.resolve("ticket.md"))
    }

    @Test
    fun `a stream is copied up to its limit, and one past it leaves no file`() {
        val dir = folder.fresh("ACME-1", 1)

        val written = folder.copy(dir, "attachments/ok.bin", ByteArrayInputStream(ByteArray(10)), maxBytes = 10)

        assertThat(written).isEqualTo(10)
        assertThatThrownBy { folder.copy(dir, "attachments/big.bin", ByteArrayInputStream(ByteArray(11)), maxBytes = 10) }
            .isInstanceOf(TooLarge::class.java)
        assertThat(dir.resolve("attachments/big.bin")).doesNotExist()
    }

    @Test
    fun `a file name keeps only what a file system takes`() {
        assertThat(SnapshotFolder.safeName("dir/b:c?.png", "fallback")).isEqualTo("b_c_.png")
        assertThat(SnapshotFolder.safeName("  report.pdf ", "fallback")).isEqualTo("report.pdf")
        assertThat(SnapshotFolder.safeName("", "attachment-10001")).isEqualTo("attachment-10001")
        assertThat(SnapshotFolder.safeName(null, "attachment-10001")).isEqualTo("attachment-10001")
        assertThat(SnapshotFolder.safeName("..", "attachment-10001")).isEqualTo("attachment-10001")
    }

    @Test
    fun `the folder lists its tasks and their snapshots, and deletes either`() {
        folder.fresh("ACME-1", 1)
        folder.fresh("ACME-1", 3)
        folder.fresh("ACME-2", 1)
        Files.createDirectories(folder.root().resolve("not-a-key"))

        assertThat(folder.keys()).containsExactlyInAnyOrder("ACME-1", "ACME-2")
        assertThat(folder.numbers("ACME-1")).containsExactlyInAnyOrder(1, 3)

        folder.delete("ACME-1", 3)
        folder.deleteTask("ACME-2")

        assertThat(folder.numbers("ACME-1")).containsExactly(1)
        assertThat(folder.keys()).containsExactly("ACME-1")
    }

    @Test
    fun `a folder that was never made lists nothing`() {
        assertThat(folder.keys()).isEmpty()
        assertThat(folder.numbers("ACME-1")).isEmpty()
    }
}
