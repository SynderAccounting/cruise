package com.synder.cruise.delivery.docs

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import mu.KotlinLogging
import org.springframework.stereotype.Component

private val logger = KotlinLogging.logger {}

/**
 * Where phase documents are stored, as configured in Settings. Every selected target gets a copy.
 *
 * One place parses the setting, so "is GitHub a target" has a single answer. That matters more than it
 * sounds: [git] drives three things that must agree — whether the prompt asks the agent to commit its
 * document, whether `docs/{key}/` is in the clone's exclude list (added when it is not a target, lifted again when
 * it is), and whether the portal commits the document itself. Git ignore rules apply only to UNTRACKED files, so an
 * excluded path is a path `git add` refuses; if those three ever disagree, a session runs a command git rejects —
 * which is why a session reads the answer once. Phase documents and a bug fix's report ([BugFixReports]) follow it alike.
 *
 * Not cached here — [DeliverySettingsResolver] already caches and evicts on write, so a change in Settings
 * takes effect on the next call with no restart.
 */
@Component
class DocumentStorageTargets(
    private val settings: DeliverySettingsResolver,
) {
    /** S3 is a target: documents are written to the configured bucket. */
    fun s3(): Boolean = S3 in selected()

    /** The portal's own directory is a target: documents outlive the worktree without any external service. */
    fun local(): Boolean = LOCAL in selected()

    /** The task branch is a target: documents are committed and ride into the pull request. */
    fun git(): Boolean = GITHUB in selected()

    /** Any target addressable through [PhaseDocumentStore] — which is every target except the branch. */
    fun anyContentStore(): Boolean = s3() || local()

    /**
     * The configured targets, upper-cased and filtered to the ones that exist. An unknown name is dropped
     * with a warning rather than failing: a typo in one setting must not take the portal down. With nothing
     * chosen — no row, or none of its entries usable — the answer is [LOCAL]: the portal's own folder, which
     * needs nothing set up and puts nothing into anybody's repository or bucket unasked.
     */
    private fun selected(): Set<String> {
        val configured = settings.getList(DeliverySettingKeys.DOC_STORAGE_TARGETS, listOf(LOCAL))
        val known = configured.map { it.trim().uppercase() }.filter { it in ALL }.toSet()
        val unknown = configured.map { it.trim().uppercase() }.filterNot { it in ALL }
        if (unknown.isNotEmpty()) {
            logger.warn { "docs: ignoring unknown storage target(s) ${unknown.joinToString()} — known are ${ALL.joinToString()}" }
        }
        return known.ifEmpty { setOf(LOCAL) }
    }

    companion object {
        const val S3 = "S3"
        const val LOCAL = "LOCAL"
        const val GITHUB = "GITHUB"
        private val ALL = setOf(S3, LOCAL, GITHUB)
    }
}
