package com.synder.cruise.sources

/** The image attachments read from an issue: at most [maxCount] of them, none larger than [maxBytes]. */
data class AttachmentLimits(
    val maxCount: Int,
    val maxBytes: Long,
) {
    internal fun toJson(): Map<String, Any> = linkedMapOf("maxCount" to maxCount, "maxBytes" to maxBytes)
}
