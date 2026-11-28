package com.synder.cruise.integration.github

/** One GraphQL page of a pull request's review threads: how many are unresolved, and the next page's cursor (null on the last). */
internal data class ReviewThreadsPage(
    val unresolved: Int,
    val nextCursor: String?,
)
