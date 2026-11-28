package com.synder.cruise.sources.collector.service

import com.synder.cruise.delivery.service.GitExecutor
import com.synder.cruise.integration.CredentialResolver
import com.synder.cruise.sources.canonicalSourceSettings
import com.synder.cruise.sources.collector.FakeItems
import com.synder.cruise.sources.collector.NoPortalClone
import com.synder.cruise.sources.collector.PortalClones
import com.synder.cruise.sources.collector.deliverySettings
import com.synder.cruise.sources.collector.domain.SnapshotStatus
import com.synder.cruise.sources.collector.domain.SnapshotTrigger
import com.synder.cruise.sources.collector.domain.SourceItem
import com.synder.cruise.sources.collector.domain.SourceItemKind
import com.synder.cruise.sources.collector.domain.SourceItemStatus
import com.synder.cruise.sources.collector.domain.SourceSnapshot
import com.synder.cruise.sources.collector.task
import com.synder.cruise.sources.collector.withId
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Path
import java.util.zip.GZIPInputStream
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.mockito.Mockito
import org.springframework.web.server.ResponseStatusException

/** The code a snapshot read, as an archive out of the portal's clone — on real git, in a temporary directory. */
class SnapshotArchiveServiceTest {
    @TempDir lateinit var base: Path

    private val git = GitExecutor()
    private val items = FakeItems()
    private val snapshot =
        SourceSnapshot(
            taskId = task().id!!,
            number = 1,
            trigger = SnapshotTrigger.REFRESH,
            requestedBy = "x",
            status = SnapshotStatus.READY,
        ).withId()

    private fun sh(
        dir: File,
        vararg args: String,
    ): String {
        val result = git.run(dir, args.toList())
        check(result.ok) { "git ${args.joinToString(" ")}: ${result.output}" }
        return result.output.trim()
    }

    /** A repository with one commit holding [file] = [text]; answers the commit. */
    private fun commit(
        dir: File,
        file: String,
        text: String,
    ): String {
        File(dir, file).writeText(text)
        sh(dir, "add", file)
        sh(dir, "-c", "user.name=t", "-c", "user.email=t@t", "commit", "-q", "-m", "add $file")
        return sh(dir, "rev-parse", "HEAD")
    }

    private fun archive() =
        SnapshotArchiveService(
            items.repository,
            PortalClones(deliverySettings(base), canonicalSourceSettings()),
            git,
            Mockito.mock(CredentialResolver::class.java),
        )

    private fun recorded(
        repo: String,
        commit: String,
    ) = items.repository.save(
        SourceItem(
            snapshotId = snapshot.id!!,
            sourceId = "repository:$repo",
            kind = SourceItemKind.REPOSITORY,
            title = "$repo @ production",
            revision = commit,
            status = SourceItemStatus.LOADED,
            reason = "a repository of the task",
            loadedBy = "collector",
        ),
    )

    /** The archive's bytes, unzipped — the tar's names and contents are plain text in it. */
    private fun unzipped(source: ArchiveSource): String {
        val out = ByteArrayOutputStream()
        archive().stream(source, out)
        return GZIPInputStream(out.toByteArray().inputStream()).readBytes().toString(Charsets.ISO_8859_1)
    }

    @Test
    fun `the archive is the repository at the snapshot's commit, every path under its name`() {
        val core = File(base.toFile(), "core").apply { mkdirs() }
        sh(core, "init", "-q")
        val read = commit(core, "README.md", "the code the snapshot read")
        commit(core, "README.md", "a later change")
        recorded("core", read)

        val tar = unzipped(archive().prepare(snapshot, "core"))

        assertThat(tar).contains("core/README.md").contains("the code the snapshot read").doesNotContain("a later change")
    }

    @Test
    fun `a commit the clone has not fetched yet is fetched once, then archived`() {
        val origin = File(base.toFile(), "origin-core").apply { mkdirs() }
        sh(origin, "init", "-q")
        commit(origin, "README.md", "first")
        sh(base.toFile(), "clone", "-q", origin.absolutePath, "core")
        val later = commit(origin, "README.md", "pushed after the clone")
        recorded("core", later)

        val tar = unzipped(archive().prepare(snapshot, "core"))

        assertThat(tar).contains("pushed after the clone")
    }

    /**
     * A repository the snapshot did not read is 404; one the portal keeps no clone of — an organization whose code is not
     * kept here — is NO_PORTAL_CLONE, saying where the agent clones it and at which commit.
     */
    @Test
    fun `a repository the snapshot did not read is not found, and one the portal has no clone of is the agent's to clone`() {
        recorded("accounting-ui", "0123456789abcdef0123456789abcdef01234567")

        val notRead = runCatching { archive().prepare(snapshot, "core") }.exceptionOrNull() as ResponseStatusException

        assertThat(notRead.statusCode.value()).isEqualTo(404)
        assertThat(notRead.reason).isEqualTo("repository core is not in snapshot 1")
        assertThatThrownBy { archive().prepare(snapshot, "accounting-ui") }
            .isInstanceOf(NoPortalClone::class.java)
            .hasMessage(
                "Clone git@github.com:acme-org/accounting-ui.git at 0123456789abcdef0123456789abcdef01234567 — " +
                    "this organization's code isn't kept on Cruise",
            )
    }
}
