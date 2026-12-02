package com.synder.cruise.skills.service

import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.time.Duration
import org.springframework.stereotype.Component

/**
 * Fetches a collection's files into a staging directory and reads them: a shallow clone of a public GitHub repository's
 * default branch ([RepositoryGit]), a Claude Code plugin of a marketplace on GitHub ([PluginFetcher]), or an uploaded
 * archive unpacked safely ([SkillArchive]). Either way the files are made fit to keep ([CollectionTree]) and scanned
 * ([SkillScanner]); one holding no `SKILL.md` is nothing to install. Throws [CollectionProblem] saying why it cannot.
 *
 * A clone is held to [limits] while git writes it, and to [cloneTimeout] — a plugin's clones all together — which leaves the
 * request time to answer before a proxy in front of the portal gives up on it.
 */
@Component
class SkillFetcher(
    private val repositories: RepositoryGit,
    private val plugins: PluginFetcher,
    private val limits: CollectionLimits = CollectionLimits(),
    private val cloneTimeout: Duration = CLONE_TIMEOUT,
) {
    /** Where git clones a repository from: GitHub. A test hands it a repository of its own and puts this one back. */
    internal var cloneAddress: (GitHubSkillRepository) -> String
        get() = repositories.cloneAddress
        set(value) {
            repositories.cloneAddress = value
        }

    fun fromGitHub(
        repository: GitHubSkillRepository,
        stage: File,
    ): FetchedCollection {
        val dir = File(stage, "repository")
        val commit = repositories.clone(repository, dir, cloneTimeout)
        return read(dir.toPath(), repository.address, commit, REPOSITORY, rootName = repository.repo)
    }

    fun fromPlugin(
        source: PluginSource,
        stage: File,
    ): FetchedCollection = plugins.fetch(source, stage, cloneTimeout)

    fun fromArchive(
        upload: UploadedArchive,
        stage: File,
    ): FetchedCollection {
        val archive = File(stage, "upload.zip").toPath()
        copy(upload, archive)
        val dir = Files.createDirectory(File(stage, "archive").toPath())
        SkillArchive.extract(archive, dir, limits)
        return read(dir, fileNameOf(upload.fileName), null, "The archive", rootName = null)
    }

    private fun read(
        dir: Path,
        sourceUrl: String?,
        commit: String?,
        what: String,
        rootName: String?,
    ): FetchedCollection {
        val bytes = CollectionTree.prepare(dir, limits, what)
        val scan = SkillScanner.scan(dir.toFile(), rootName, limits.maxSkills)
        if (scan.skills.isEmpty()) throw CollectionProblem("$what holds no SKILL.md, four folders deep at most: there is nothing to install")
        if (scan.skills.size > limits.maxSkills) throw CollectionProblem(limits.tooManySkills(what))
        return FetchedCollection(dir, sourceUrl, commit, scan, bytes)
    }

    /** Copies the upload to [target], never more than an archive may be: the size the browser sent is not taken on trust. */
    private fun copy(
        upload: UploadedArchive,
        target: Path,
    ) {
        upload.open().use { input ->
            Files.newOutputStream(target, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE).use { out ->
                val buffer = ByteArray(BUFFER)
                var written = 0L
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    written += n
                    if (written > MAX_ARCHIVE_BYTES) throw SkillRefusal.archiveTooLarge(SkillArchive.sizeText(MAX_ARCHIVE_BYTES))
                    out.write(buffer, 0, n)
                }
            }
        }
    }

    companion object {
        /** The largest archive of skills uploaded. */
        const val MAX_ARCHIVE_BYTES: Long = 50L * 1024 * 1024

        /**
         * How long a clone may take: an install answers within its request, and the proxies in front of the portal give up on
         * one after 100 s (Cloudflare) and 120 s (the UI's nginx on the install and update routes).
         */
        val CLONE_TIMEOUT: Duration = Duration.ofSeconds(80)

        private const val REPOSITORY = "The repository"

        private const val BUFFER = 64 * 1024
        private const val FILE_NAME = 200

        private val CONTROL = Regex("\\p{Cc}")

        /** The uploaded file's own name, as a person recognises it: no folder a browser put before it, no control character. */
        internal fun fileNameOf(name: String?): String? =
            name
                ?.substringAfterLast('/')
                ?.substringAfterLast('\\')
                ?.replace(CONTROL, "")
                ?.trim()
                ?.take(FILE_NAME)
                ?.takeIf { it.isNotEmpty() }
    }
}
