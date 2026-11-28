package com.synder.cruise.delivery.config

/** The same for a QA bug as its fix goes: the keys of `delivery.bug-status-map` ([DeliverySettingsResolver.bugStatus]). */
enum class BugStep(
    val key: String,
) {
    /** The fix session starts. */
    FIX_START("fixStart"),

    /** The fix's pull request is open. */
    FIX_PR_OPEN("fixPrOpen"),

    /** The fix's pull request got its first approval. */
    REVIEW_ACTIVITY("reviewActivity"),

    /** A reviewer asked for changes on the fix's pull request. */
    CHANGES_REQUESTED("changesRequested"),

    /** The fix's pull request is merged. */
    FIX_MERGED("fixMerged"),

    /** The status QA sets on a bug that is still broken after its fix: what re-queues a merged fix. */
    REWORK("rework"),
}
