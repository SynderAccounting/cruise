package com.synder.cruise.integration.github

enum class MergeMethod(
    val value: String,
) {
    SQUASH("squash"),
    MERGE("merge"),
    REBASE("rebase"),
}
