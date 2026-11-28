package com.synder.cruise.delivery.docs

import java.nio.charset.StandardCharsets
import mu.KotlinLogging
import software.amazon.awssdk.core.sync.RequestBody
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.model.Delete
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest
import software.amazon.awssdk.services.s3.model.DeleteObjectsRequest
import software.amazon.awssdk.services.s3.model.GetObjectRequest
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request
import software.amazon.awssdk.services.s3.model.NoSuchKeyException
import software.amazon.awssdk.services.s3.model.ObjectIdentifier
import software.amazon.awssdk.services.s3.model.PutObjectRequest

private val logger = KotlinLogging.logger {}

/**
 * Phase documents in an S3 bucket, keyed `{prefix}/{issueKey}/{repo}/{fileName}`. The prefix is the configured folder, then
 * the project's own folder — its storage key — for every project but the root project, whose storage key is empty: its documents
 * stay where they always were, and another project of the organization, sharing the folder setting, never reads them.
 *
 * The issue key comes before the repository so one prefix delete removes a whole task, and the
 * repository is in the key at all because a phase writes its document per repo target.
 *
 * Only [read] is forgiving — a document that was never written is a normal answer, not a fault.
 * Every other failure propagates: losing a phase's product quietly is worse than a phase that stops
 * and says why.
 */
class S3PhaseDocumentStore(
    private val s3: S3Client,
    private val config: S3StorageConfig,
    /** The folder of the project the work running now belongs to: its storage key, empty for the root project's. Read on every call. */
    private val projectFolder: () -> String = { "" },
) : PhaseDocumentStore {
    override fun enabled(): Boolean = true

    override fun sourceName(): String = "s3"

    /**
     * Null when the bucket is usable; otherwise why it is not, in a sentence fit to show a manager.
     *
     * Proves the three things a phase actually needs, in the order they fail: the bucket can be listed under
     * our own prefix, an object can be written there, and it can be deleted again.
     *
     * Not `headBucket`. That sends no prefix, so a least-privilege policy scoped with an `s3:prefix` condition
     * refuses it — and even when allowed it proves only that the bucket exists. A key pair with list access
     * and no `s3:PutObject` would pass it and then drop every document, which is the exact failure this check
     * exists to catch.
     *
     * The probe object is deleted on the way out. If the delete is what fails, it stays — and the caller is
     * told, which beats a bucket that silently accumulates them.
     */
    fun reachabilityProblem(): String? {
        val folder = config.normalizedFolder()
        val probeKey = listOfNotNull(folder.ifEmpty { null }, PROBE_NAME).joinToString("/")
        try {
            s3.listObjectsV2(
                ListObjectsV2Request
                    .builder()
                    .bucket(config.bucket)
                    .prefix(folder)
                    .maxKeys(1)
                    .build(),
            )
        } catch (e: Exception) {
            return "Cannot list s3://${config.bucket}/$folder — ${reason(e)}"
        }
        try {
            s3.putObject(
                PutObjectRequest
                    .builder()
                    .bucket(config.bucket)
                    .key(probeKey)
                    .contentType(MARKDOWN)
                    .build(),
                RequestBody.fromString("cruise-portal storage check", StandardCharsets.UTF_8),
            )
        } catch (e: Exception) {
            return "Cannot write to s3://${config.bucket}/$probeKey — ${reason(e)}"
        }
        return try {
            s3.deleteObject(
                DeleteObjectRequest
                    .builder()
                    .bucket(config.bucket)
                    .key(probeKey)
                    .build(),
            )
            null
        } catch (e: Exception) {
            "Wrote s3://${config.bucket}/$probeKey but cannot delete it — ${reason(e)}"
        }
    }

    /** The useful half of an AWS error: its own sentence, without the SDK's trailing request-id apparatus. */
    private fun reason(e: Exception): String = (e.message ?: e::class.simpleName.orEmpty()).substringBefore(" (Service:").take(300)

    override fun save(
        issueKey: String,
        repo: String,
        fileName: String,
        content: String,
    ) {
        val key = key(issueKey, repo, fileName)
        s3.putObject(
            PutObjectRequest
                .builder()
                .bucket(config.bucket)
                .key(key)
                .contentType(MARKDOWN)
                .build(),
            RequestBody.fromString(content, StandardCharsets.UTF_8),
        )
        logger.info { "docs: stored s3://${config.bucket}/$key (${content.length} chars)" }
    }

    override fun read(
        issueKey: String,
        repo: String,
        fileName: String,
    ): String? {
        val key = key(issueKey, repo, fileName)
        return try {
            s3
                .getObjectAsBytes(
                    GetObjectRequest
                        .builder()
                        .bucket(config.bucket)
                        .key(key)
                        .build(),
                ).asString(StandardCharsets.UTF_8)
        } catch (_: NoSuchKeyException) {
            null
        }
    }

    override fun list(
        issueKey: String,
        repo: String,
    ): List<String> {
        val prefix = "${dirKey(issueKey, repo)}/"
        return keysUnder(prefix)
            .map { it.removePrefix(prefix) }
            .filter { it.isNotBlank() && !it.contains('/') }
    }

    override fun delete(
        issueKey: String,
        repo: String,
        fileName: String,
    ) {
        s3.deleteObject(
            DeleteObjectRequest
                .builder()
                .bucket(config.bucket)
                .key(key(issueKey, repo, fileName))
                .build(),
        )
    }

    override fun deleteAll(issueKey: String) {
        val prefix = "${(prefix() + segment(issueKey)).joinToString("/")}/"
        val keys = keysUnder(prefix)
        keys.forEach { key ->
            s3.deleteObject(
                DeleteObjectRequest
                    .builder()
                    .bucket(config.bucket)
                    .key(key)
                    .build(),
            )
        }
        if (keys.isNotEmpty()) logger.info { "docs: deleted ${keys.size} document(s) under $prefix" }
    }

    /**
     * Every document of the project the work runs for — a project deleted on the platform admin panel:
     * the keys of the objects under exactly `{folder}/{storage key}/`, the trailing slash included, so a sibling whose
     * key only starts the same (`acme-web2`) is never listed. Listed once, before anything is deleted ([deleteKeys]): a project
     * made again with the same key afterwards keeps the documents it writes. Refused for a project with no folder of its own —
     * The root project's documents sit at the folder's root, which holds every other project's folder too. A listing that fails throws.
     */
    fun projectFolderKeys(): List<String> {
        val folder = projectFolder()
        require(folder.isNotEmpty()) { "A project with no folder of its own: its documents share the folder's root with every other project's" }
        val prefix = "${prefix().joinToString("/")}/"
        return keysUnder(prefix).filter { it.startsWith(prefix) }
    }

    /**
     * Deletes [keys] — as [projectFolderKeys] listed them — [DELETE_BATCH] to a request, as S3's `DeleteObjects` takes them.
     * Best-effort: a batch S3 refuses, or the keys of it S3 names as not deleted, are logged and counted, and the next batch
     * goes on. Never throws.
     */
    fun deleteKeys(keys: List<String>): KeysDeletion {
        var failed = 0
        keys.chunked(DELETE_BATCH).forEach { batch ->
            try {
                val answer =
                    s3.deleteObjects(
                        DeleteObjectsRequest
                            .builder()
                            .bucket(config.bucket)
                            .delete(
                                Delete
                                    .builder()
                                    .objects(batch.map { ObjectIdentifier.builder().key(it).build() })
                                    .quiet(true)
                                    .build(),
                            ).build(),
                    )
                val errors = answer.errors().orEmpty()
                failed += errors.size
                errors.firstOrNull()?.let {
                    logger.warn {
                        "docs: ${errors.size} of ${batch.size} document(s) in s3://${config.bucket} not deleted, e.g. ${it.key()}: ${it.code()} ${it.message()}"
                    }
                }
            } catch (e: Exception) {
                failed += batch.size
                logger.warn { "docs: a batch of ${batch.size} document(s) in s3://${config.bucket} not deleted: ${reason(e)}" }
            }
        }
        logger.info { "docs: deleted ${keys.size - failed} of ${keys.size} document(s) of a deleted project in s3://${config.bucket}" }
        return KeysDeletion(deleted = keys.size - failed, failed = failed)
    }

    /** What [deleteKeys] did: [deleted] objects gone, [failed] left. */
    data class KeysDeletion(
        val deleted: Int,
        val failed: Int,
    )

    /**
     * Every key under [prefix]. S3 answers a listing a page at a time — 1000 keys at most — and a page that is not the last
     * says so with a token for the next; read as one page, a task with more documents than that kept the rest after its
     * deletion.
     */
    private fun keysUnder(prefix: String): List<String> {
        val keys = mutableListOf<String>()
        var token: String? = null
        do {
            val page =
                s3.listObjectsV2(
                    ListObjectsV2Request
                        .builder()
                        .bucket(config.bucket)
                        .prefix(prefix)
                        .continuationToken(token)
                        .build(),
                )
            keys += page.contents().map { it.key() }
            token = page.nextContinuationToken().takeIf { page.isTruncated == true }
        } while (token != null)
        return keys
    }

    /** [fileName] may be a path below the repository's folder (`ACME-2/fix-report.md`); each of its segments is checked. */
    private fun key(
        issueKey: String,
        repo: String,
        fileName: String,
    ): String = "${dirKey(issueKey, repo)}/${fileName.split('/').joinToString("/") { segment(it) }}"

    private fun dirKey(
        issueKey: String,
        repo: String,
    ): String = (prefix() + segment(issueKey) + segment(repo)).joinToString("/")

    /** The folder, then the project's own folder unless it is the root project's — the segments every key of the project starts with. */
    private fun prefix(): List<String> = listOfNotNull(config.normalizedFolder().ifEmpty { null }, projectFolder().ifEmpty { null }?.let(::segment))

    /** A key segment the caller supplied: never blank, never a path, never a way out of the prefix. */
    private fun segment(value: String): String {
        require(value.isNotBlank()) { "A document key segment must not be blank" }
        require(!value.contains('/') && !value.contains('\\')) { "A document key segment must not contain a path: $value" }
        require(!value.contains("..")) { "A document key segment must not contain '..': $value" }
        require(value.trim() != ".") { "A document key segment must not be '.'" }
        return value.trim()
    }

    companion object {
        private const val MARKDOWN = "text/markdown; charset=utf-8"

        /** Written and removed by [canReach]; never a phase document, so the name sits outside the map. */
        private const val PROBE_NAME = ".cruise-storage-check"

        /** The most keys one `DeleteObjects` request takes. */
        const val DELETE_BATCH = 1000
    }
}
