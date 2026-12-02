package com.synder.cruise.skills.dto

/** A collection a check for updates could not read the source of, and why ([reason]). */
data class CheckProblemResponse(
    val collectionId: String,
    val reason: String,
)
