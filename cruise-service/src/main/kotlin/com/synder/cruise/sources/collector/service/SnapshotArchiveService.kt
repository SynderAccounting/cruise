package com.synder.cruise.sources.collector.service

import com.synder.cruise.delivery.service.GitExecutor
import com.synder.cruise.delivery.service.RepoLocks
import com.synder.cruise.integration.CredentialResolver
import com.synder.cruise.integration.IntegrationKeys
import com.synder.cruise.shared.process.PortalGit
import com.synder.cruise.shared.process.ProcessTree
import com.synder.cruise.sources.collector.NoPortalClone
import com.synder.cruise.sources.collector.PortalClones
import com.synder.cruise.sources.collector.domain.SourceItemStatus
import com.synder.cruise.sources.collector.domain.SourceSnapshot
import com.synder.cruise.sources.collector.repository.SourceItemRepository
import jakarta.annotation.PreDestroy
import java.io.File
import java.io.OutputStream
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.web.server.ResponseStatusException

/**
 * The code a snapshot read, as an archive: `git archive` of the commit the snapshot recorded for a repository, out of the
 * portal's own clone and streamed as it is made — so an agent reads the code the phases read without a GitHub token of its
 * own. A commit the clone does not have yet is fetched once, under the clone's lock, with the portal's token. A repository
 * the portal keeps no clone of ([PortalClones]) — an organization whose sessions don't run here — has no archive: the
 * agent clones it itself.
 */
@Service
class SnapshotArchiveService(
    private val items: SourceItemRepository,
    private val clones: PortalClones,
    private val gitExecutor: GitExecutor,
    private val credentials: CredentialResolver,
) {
    /**
     * Stops an archive that outlives the git timeout — git stopped, its output closed, the answer ended with it — so a git
     * that hangs mid-write cannot hold the request's thread for good.
     */
    private val deadlines = Executors.newSingleThreadScheduledExecutor { work -> Thread(work, "archive-deadline").apply { isDaemon = true } }

    /**
     * [repo] of [snapshot], ready to stream — or a refusal saying why there is none: 404 for a repository the snapshot did
     * not read, 409 [NoPortalClone] for one the portal keeps no clone of.
     */
    fun prepare(
        snapshot: SourceSnapshot,
        repo: String,
    ): ArchiveSource {
        val item =
            items
                .findBySnapshotIdAndSourceId(snapshot.id!!, "$REPOSITORY$repo")
                ?.takeIf { it.status == SourceItemStatus.LOADED && it.revision != null }
                ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "repository $repo is not in snapshot ${snapshot.number}")
        val name = item.sourceId.removePrefix(REPOSITORY)
        // Never anything but a commit on git's command line — not even a value the portal wrote itself.
        val commit =
            item.revision!!.takeIf { COMMIT.matches(it) } ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "no commit of $name in the snapshot")
        // An organization whose code is not kept here: the agent clones it itself, at the snapshot's commit.
        val clone = clones.of(name) ?: throw NoPortalClone(name, clones.agentCloneUrlOf(name), commit)
        ensureCommit(clone, name, commit)
        return ArchiveSource(name, clone, commit)
    }

    /** Writes the archive of [source] — a gzipped tar, every path under `<repo>/` — to [out] as git makes it. */
    fun stream(
        source: ArchiveSource,
        out: OutputStream,
    ) {
        PortalGit.neutralize(source.clone)
        val process =
            PortalGit
                .builder(listOf("archive", "--format=tar.gz", "--prefix=${source.repo}/", source.commit), source.clone)
                .redirectError(ProcessBuilder.Redirect.DISCARD)
                .start()
        val timeout = gitExecutor.timeout().toMillis()
        val deadline = deadlines.schedule({ ProcessTree.kill(process) }, timeout, TimeUnit.MILLISECONDS)
        try {
            process.inputStream.use { it.copyTo(out) }
            val ended = process.waitFor(timeout, TimeUnit.MILLISECONDS)
            check(ended && process.exitValue() == 0) { "git archive of ${source.repo} at ${source.commit} did not finish" }
        } finally {
            deadline.cancel(false)
            if (process.isAlive) ProcessTree.kill(process)
        }
    }

    @PreDestroy
    fun shutDown() {
        deadlines.shutdownNow()
    }

    private fun ensureCommit(
        clone: File,
        repo: String,
        commit: String,
    ) {
        if (has(clone, commit)) return
        RepoLocks.withLock(clone) {
            if (has(clone, commit)) return@withLock
            // The portal's own GitHub token: reads are the portal's, never a person's.
            val fetched = gitExecutor.run(clone, listOf("fetch", "origin", commit), credentials.resolveOrNull(IntegrationKeys.GITHUB_TOKEN))
            if (!fetched.ok || !has(clone, commit)) {
                throw ResponseStatusException(
                    HttpStatus.BAD_GATEWAY,
                    "commit $commit of $repo could not be fetched: ${fetched.output.take(MAX_SAID)}",
                )
            }
        }
    }

    private fun has(
        clone: File,
        commit: String,
    ): Boolean = gitExecutor.run(clone, listOf("cat-file", "-e", "$commit^{commit}")).ok

    private companion object {
        const val REPOSITORY = "repository:"
        val COMMIT = Regex("[0-9a-f]{7,64}")
        const val MAX_SAID = 300
    }
}
