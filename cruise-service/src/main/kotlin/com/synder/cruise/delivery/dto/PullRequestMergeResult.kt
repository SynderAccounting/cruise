package com.synder.cruise.delivery.dto

/**
 * One repository's answer to Merge or Merge all: [pullRequest] as the card names it (`api #1255`), and [reason] — why it was
 * skipped or failed, or what else happened to a merged one (its branch deleted, or not).
 */
data class PullRequestMergeResult(
    val repo: String,
    val pullRequest: String,
    val outcome: PullRequestMergeOutcome,
    val reason: String? = null,
)
