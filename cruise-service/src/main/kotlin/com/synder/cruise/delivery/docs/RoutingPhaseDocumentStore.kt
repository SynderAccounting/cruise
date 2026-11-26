package com.synder.cruise.delivery.docs

import mu.KotlinLogging

private val logger = KotlinLogging.logger {}

/**
 * The store every caller injects, dispatching to whichever content stores Settings has selected.
 *
 * It is itself a [PhaseDocumentStore], and that is deliberate: it means the twenty-odd places that already
 * depend on this interface did not have to change when storage became configurable. Only the meaning of
 * [enabled] moved — it now answers "is at least one content store selected", which for the GitHub-only
 * default is false, routing every caller down the branch-and-worktree path it already had.
 *
 * The branch is not among the stores here. Committing a document needs a branch, a working copy and a
 * committer identity that this interface neither carries nor should; that target is
 * [DocumentStorageTargets.git], acted on by the phase lifecycle where those things are already in hand.
 *
 * Stores arrive as lambdas because the S3 client is rebuilt when its settings change.
 */
class RoutingPhaseDocumentStore(
    private val targets: DocumentStorageTargets,
    private val s3: () -> PhaseDocumentStore?,
    private val local: () -> PhaseDocumentStore,
) : PhaseDocumentStore {
    override fun enabled(): Boolean = targets.anyContentStore()

    /**
     * Writes to every selected store. One store failing is a warning while another succeeded — redundancy is
     * what selecting several targets buys, so a broken one must not cost the phase its product. All of them
     * failing throws: the document then exists nowhere durable, and a phase that reports success having lost
     * its output is the failure this storage work exists to prevent.
     */
    override fun save(
        issueKey: String,
        repo: String,
        fileName: String,
        content: String,
    ) {
        val stores = selected()
        if (stores.isEmpty()) {
            // [enabled] answers "a content target is selected"; [selected] drops the ones that cannot be
            // reached. An empty list here therefore means a target WAS chosen and is unusable — incomplete S3
            // credentials, typically — rather than that storage is off. Returning quietly would lose the
            // document with no error at all, which is the single outcome this class exists to prevent.
            if (!targets.anyContentStore()) return
            throw IllegalStateException(
                "Could not store $issueKey/$repo/$fileName: a storage target is selected but none is usable — " +
                    "check Settings → Files",
            )
        }
        val failures = mutableListOf<String>()
        var saved = 0
        for ((name, store) in stores) {
            try {
                store.save(issueKey, repo, fileName, content)
                saved++
            } catch (e: Exception) {
                failures += "$name (${e.message})"
                logger.warn { "docs: $name refused $issueKey/$repo/$fileName — ${e.message}" }
            }
        }
        if (saved == 0) {
            throw IllegalStateException(
                "Could not store $issueKey/$repo/$fileName in any configured target: ${failures.joinToString("; ")}",
            )
        }
        if (failures.isNotEmpty()) {
            logger.warn { "docs: $issueKey/$repo/$fileName stored in $saved of ${stores.size} target(s); missed ${failures.joinToString("; ")}" }
        }
    }

    override fun saveOwnCopy(
        issueKey: String,
        repo: String,
        fileName: String,
        content: String,
    ) {
        if (targets.anyContentStore()) save(issueKey, repo, fileName, content) else local().save(issueKey, repo, fileName, content)
    }

    /** Whichever store answers first; never its own name, since it holds nothing itself. */
    override fun sourceName(): String = selected().firstOrNull()?.second?.sourceName() ?: "none"

    override fun read(
        issueKey: String,
        repo: String,
        fileName: String,
    ): String? = readWithSource(issueKey, repo, fileName)?.first

    /**
     * The first selected store that has it, in priority order, and its name. A store that throws is skipped
     * rather than fatal — a document another target still holds is not worth failing a read over.
     *
     * The name matters as much as the content: with S3 and the local disk both selected, a card saying only
     * "stored" leaves the reader unable to tell which copy they are looking at, and that is exactly the
     * confusion that made a working local setup look like a broken S3 one.
     */
    override fun readWithSource(
        issueKey: String,
        repo: String,
        fileName: String,
    ): Pair<String, String>? {
        for ((name, store) in readSources()) {
            val content =
                try {
                    store.read(issueKey, repo, fileName)
                } catch (e: Exception) {
                    logger.warn { "docs: could not read $issueKey/$repo/$fileName from $name — ${e.message}" }
                    null
                }
            if (content != null) return content to store.sourceName()
        }
        return null
    }

    /** Every name any selected store knows, deduplicated — a document may exist in one target and not another. */
    override fun list(
        issueKey: String,
        repo: String,
    ): List<String> =
        readSources()
            .flatMap { (name, store) ->
                try {
                    store.list(issueKey, repo)
                } catch (e: Exception) {
                    logger.warn { "docs: could not list $issueKey/$repo from $name — ${e.message}" }
                    emptyList()
                }
            }.distinct()
            .sorted()

    override fun delete(
        issueKey: String,
        repo: String,
        fileName: String,
    ) = eachStore("delete $issueKey/$repo/$fileName") { it.delete(issueKey, repo, fileName) }

    override fun deleteAll(issueKey: String) = eachStore("delete every document of $issueKey") { it.deleteAll(issueKey) }

    /**
     * S3 while it is not selected but its settings still reach it; the local disk is never retired — see [readSources].
     * A last resort, so settings it cannot be built from are no store rather than an error every reader would meet.
     */
    override fun retired(): PhaseDocumentStore? {
        if (targets.s3()) return null
        return try {
            s3()
        } catch (e: Exception) {
            logger.warn { "docs: S3 is no longer selected and its settings cannot be used to read what it holds — ${e.message}" }
            null
        }
    }

    /**
     * Deletions run everywhere and never throw: a target that refused keeps a copy nobody asked it to keep,
     * which is worth a warning, but failing the caller would leave the other targets untouched too. The [retired] store
     * is among them: a document deleted everywhere else must not come back from there, nor outlive its task.
     */
    private fun eachStore(
        what: String,
        action: (PhaseDocumentStore) -> Unit,
    ) {
        for ((name, store) in readSources() + listOfNotNull(retired()?.let { "S3 (not selected)" to it })) {
            try {
                action(store)
            } catch (e: Exception) {
                logger.warn { "docs: could not $what in $name — ${e.message}" }
            }
        }
    }

    /**
     * The selected content stores in read-priority order: S3 first, then the local disk. S3 is skipped when
     * it is selected but not configured — a half-filled settings form must not take the whole phase down.
     */
    private fun selected(): List<Pair<String, PhaseDocumentStore>> =
        buildList {
            if (targets.s3()) {
                s3()?.let { add("S3" to it) }
                    ?: logger.warn { "docs: S3 is a selected storage target but its settings are incomplete — skipping it" }
            }
            if (targets.local()) add("local disk" to local())
        }

    /**
     * [selected], then the portal's own directory when it is not among them: the copy [saveOwnCopy] keeps is read and
     * deleted wherever documents are, or a document an external analyst handed over under a GitHub-only setting would
     * be invisible until IMPLEMENT put it on the branch — and would outlive the task that owned it.
     */
    private fun readSources(): List<Pair<String, PhaseDocumentStore>> = if (targets.local()) selected() else selected() + ("portal copy" to local())
}
