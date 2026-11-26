package com.synder.cruise.shared.files

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Assumptions.assumeFalse
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/**
 * The portal's files in trees agents write: a link an agent leaves — to the portal's own environment, to another project —
 * is never read, written or deleted through. The two attacks of the security review, on every operation.
 */
class AgentFilesTest {
    @TempDir lateinit var base: File

    /** A project's directory — the root no operation may leave. */
    private lateinit var project: File

    /** Another organization's project beside it, with a file the first must never reach. */
    private lateinit var sibling: File
    private lateinit var secret: File

    @BeforeEach
    fun setUp() {
        project = File(base, ".projects/acme-web").apply { mkdirs() }
        sibling = File(base, ".projects/globex-web").apply { mkdirs() }
        secret = File(sibling, "secret.txt").apply { writeText("globex's secret") }
    }

    private fun link(
        at: File,
        to: Path,
    ): File {
        at.parentFile.mkdirs()
        Files.createSymbolicLink(at.toPath(), to)
        return at
    }

    /** The portal's own environment where there is a /proc (Linux), else a file of the portal's standing in for it. */
    private fun portalEnvironment(): Path =
        Path.of("/proc/self/environ").takeIf { Files.exists(it) } ?: File(base, "portal-environ").apply { writeText("DB_PASSWORD=x") }.toPath()

    @Test
    fun `a document that is a link to the portal's environment or to another project is never read`() {
        val worktree = File(project, ".worktrees/ACME-1/web")
        val implement = link(File(worktree, "docs/ACME-1/implement.md"), portalEnvironment())
        val review = link(File(worktree, "docs/ACME-1/review.md"), secret.toPath())
        File(worktree, "docs/ACME-1/plan.md").writeText("the plan")

        assertThat(AgentFiles.readText(implement, worktree)).isNull()
        assertThat(AgentFiles.readText(review, worktree)).isNull()
        assertThat(AgentFiles.isFile(review, worktree)).isFalse()
        assertThat(AgentFiles.readText(File(worktree, "docs/ACME-1/plan.md"), worktree)).isEqualTo("the plan")
        assertThat(AgentFiles.readText(File(worktree, "docs/ACME-1/research.md"), worktree)).describedAs("none there").isNull()
    }

    @Test
    fun `a directory on the way that is a link is refused too - the docs directory, or the worktree's docs`() {
        val worktree = File(project, ".worktrees/ACME-1/web").apply { mkdirs() }
        link(File(worktree, "docs"), sibling.toPath())

        assertThat(AgentFiles.readText(File(worktree, "docs/secret.txt"), worktree)).isNull()
        assertThat(AgentFiles.refusal(File(worktree, "docs/secret.txt"), worktree)).contains("is a link")
        assertThat(AgentFiles.list(File(worktree, "docs"), worktree)).isEmpty()
        assertThat(AgentFiles.openRead(File(worktree, "docs/secret.txt"), worktree)).isNull()
    }

    @Test
    fun `nothing outside the root and nothing past the size cap is read`() {
        val big = File(project, "big.md").apply { writeText("x".repeat(2048)) }

        assertThat(AgentFiles.readText(secret, project)).isNull()
        assertThat(AgentFiles.readText(big, project, maxBytes = 1024)).isNull()
        assertThat(AgentFiles.readText(big, project, maxBytes = 4096)).hasSize(2048)
    }

    @Test
    fun `a write replaces a link at the target - the file it pointed at is untouched`() {
        val staged = link(File(project, ".worktrees/ACME-1/web/docs/ACME-1/research.md"), secret.toPath())

        AgentFiles.writeText(staged, project, "the store's research")

        assertThat(Files.isSymbolicLink(staged.toPath())).isFalse()
        assertThat(staged).hasContent("the store's research")
        assertThat(secret).hasContent("globex's secret")
    }

    @Test
    fun `a write or a directory through a linked directory is refused, and nothing lands where it points`() {
        link(File(project, ".gradle"), sibling.toPath())

        assertThatThrownBy { AgentFiles.writeText(File(project, ".gradle/gradle.properties"), project, "org.gradle.jvmargs=") }
            .isInstanceOf(AgentFileRefused::class.java)
            .hasMessageContaining("is a link")
        assertThatThrownBy { AgentFiles.ensureDir(File(project, ".gradle/init.d"), project) }.isInstanceOf(AgentFileRefused::class.java)
        assertThat(File(sibling, "gradle.properties")).doesNotExist()
        assertThat(File(sibling, "init.d")).doesNotExist()
    }

    @Test
    fun `a delete of a link deletes the link, a delete through one is refused, and nothing it points at goes`() {
        val tmpLink = link(File(project, ".tmp"), sibling.toPath())
        val baseLink = link(File(project, ".qa-handover"), base.toPath())

        assertThat(AgentFiles.deleteTree(File(project, ".tmp/secret.txt"), project)).isFalse()
        assertThat(AgentFiles.deleteTree(tmpLink, project)).isTrue()
        assertThat(AgentFiles.clear(baseLink, project)).isEqualTo(1)

        assertThat(Files.exists(tmpLink.toPath(), LinkOption.NOFOLLOW_LINKS)).isFalse()
        assertThat(Files.exists(baseLink.toPath(), LinkOption.NOFOLLOW_LINKS)).isFalse()
        assertThat(secret).hasContent("globex's secret")
        assertThat(sibling).isDirectory()
    }

    @Test
    fun `a tree with links inside is deleted without following them`() {
        val run = File(project, ".tmp/0123456789ab").apply { mkdirs() }
        File(run, "build/out.txt").apply { parentFile.mkdirs() }.writeText("x")
        link(File(run, "build/sibling"), sibling.toPath())
        link(File(run, "environ"), portalEnvironment())

        assertThat(AgentFiles.deleteTree(run, project)).isTrue()

        assertThat(run).doesNotExist()
        assertThat(secret).hasContent("globex's secret")
    }

    @Test
    fun `clear deletes the entries it is told to, links as themselves, and keeps the rest`() {
        val tmp = File(project, ".tmp").apply { mkdirs() }
        File(tmp, "old").mkdirs()
        File(tmp, "live").mkdirs()
        link(File(tmp, "planted"), sibling.toPath())

        val deleted = AgentFiles.clear(tmp, project) { it.name != "live" }

        assertThat(deleted).isEqualTo(2)
        assertThat(tmp.list()).containsExactly("live")
        assertThat(secret).exists()
    }

    /** A write keeps the file's mode, as the plain writes it replaced did; a new file is rw-r--r--, never the temp file's 0600. */
    @Test
    fun `a write keeps an existing file's mode, and a new file is readable by all as before`() {
        val existing = File(project, ".git/info/exclude").apply { parentFile.mkdirs() }.apply { writeText("CLAUDE.md\n") }
        Files.setPosixFilePermissions(
            existing.toPath(),
            java.nio.file.attribute.PosixFilePermissions
                .fromString("rw-r-----"),
        )

        AgentFiles.writeText(existing, project, "CLAUDE.md\ndocs/ACME-1/\n")
        AgentFiles.writeText(File(project, ".gradle/gradle.properties"), project, "org.gradle.daemon=true\n")

        assertThat(
            java.nio.file.attribute.PosixFilePermissions
                .toString(Files.getPosixFilePermissions(existing.toPath())),
        ).isEqualTo("rw-r-----")
        assertThat(
            java.nio.file.attribute.PosixFilePermissions
                .toString(Files.getPosixFilePermissions(File(project, ".gradle/gradle.properties").toPath())),
        ).isEqualTo("rw-r--r--")
    }

    /** A delete goes on past what it cannot delete, as `deleteRecursively` did, and says it did not delete everything. */
    @Test
    fun `a delete goes on past a file it cannot delete, and says so`() {
        val run = File(project, ".tmp/0123456789ab").apply { mkdirs() }
        val locked = File(run, "locked").apply { mkdirs() }
        File(locked, "kept.txt").writeText("x")
        File(run, "a.txt").writeText("a")
        File(run, "z.txt").writeText("z")
        Files.setPosixFilePermissions(
            locked.toPath(),
            java.nio.file.attribute.PosixFilePermissions
                .fromString("r-xr-xr-x"),
        )
        try {
            assumeFalse(locked.canWrite(), "a user the directory's permissions do not bind")
            val deleted = AgentFiles.deleteTree(run, project)

            assertThat(deleted).isFalse()
            assertThat(File(run, "a.txt")).doesNotExist()
            assertThat(File(run, "z.txt")).doesNotExist()
            assertThat(File(locked, "kept.txt")).exists()
        } finally {
            Files.setPosixFilePermissions(
                locked.toPath(),
                java.nio.file.attribute.PosixFilePermissions
                    .fromString("rwxr-xr-x"),
            )
        }
        assertThat(AgentFiles.deleteTree(run, project)).describedAs("and once it can, it does").isTrue()
        assertThat(run).doesNotExist()
    }
}
