package com.synder.cruise.delivery.docs

/**
 * What it takes to reach the phase-document bucket, read from Settings.
 *
 * A value object, not `@ConfigurationProperties`: these come from the database and change at runtime, and
 * [equals] is what lets the client be cached and rebuilt exactly when one of them actually changed.
 *
 * Credentials belong to the portal, not to the person who started the phase — deliberately unlike GitHub
 * work, which runs under the task owner's own token.
 */
data class S3StorageConfig(
    val accessKey: String,
    val secretKey: String,
    val region: String,
    val bucket: String,
    val folder: String,
) {
    /** Key, secret, region and bucket all present. Anything less and S3 cannot be talked to at all. */
    fun usable(): Boolean = accessKey.isNotBlank() && secretKey.isNotBlank() && region.isNotBlank() && bucket.isNotBlank()

    /** The folder as a key segment: no leading or trailing slash, so callers can always join with one. */
    fun normalizedFolder(): String = folder.trim().trim('/')
}
