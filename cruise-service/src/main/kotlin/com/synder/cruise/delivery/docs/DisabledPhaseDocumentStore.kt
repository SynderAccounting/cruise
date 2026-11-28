package com.synder.cruise.delivery.docs

/**
 * The store when no AWS credentials are configured. It answers "nothing here" to every read and drops
 * every write, which sends each caller down the disk-then-branch path it already has. That is the
 * whole rollback lever: remove the four environment variables and the portal behaves as it did before
 * documents moved to S3.
 */
class DisabledPhaseDocumentStore : PhaseDocumentStore {
    override fun enabled(): Boolean = false

    override fun sourceName(): String = "none"

    override fun save(
        issueKey: String,
        repo: String,
        fileName: String,
        content: String,
    ) = Unit

    override fun read(
        issueKey: String,
        repo: String,
        fileName: String,
    ): String? = null

    override fun list(
        issueKey: String,
        repo: String,
    ): List<String> = emptyList()

    override fun delete(
        issueKey: String,
        repo: String,
        fileName: String,
    ) = Unit

    override fun deleteAll(issueKey: String) = Unit
}
