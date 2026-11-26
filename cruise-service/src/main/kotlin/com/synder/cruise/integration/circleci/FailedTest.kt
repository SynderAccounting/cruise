package com.synder.cruise.integration.circleci

/** One failed test of a CircleCI job, as reported by `GET /project/{slug}/{jobNumber}/tests`. */
data class FailedTest(
    val classname: String?,
    val name: String,
    /** The failure output — assertion diff or stack excerpt. Null when the runner reported none. */
    val message: String?,
)
