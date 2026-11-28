package com.synder.cruise.integration.circleci

data class Pipeline(
    val id: String,
    val number: Long,
    val state: String,
    val branch: String?,
    /** SHA of the commit that triggered this pipeline. Used to match a release's finalize commit. */
    val revision: String?,
)
