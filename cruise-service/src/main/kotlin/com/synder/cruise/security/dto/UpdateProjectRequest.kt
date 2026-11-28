package com.synder.cruise.security.dto

import jakarta.validation.constraints.Size

/** A project renamed, archived or restored, or its QA switched: one of the three at a time, the others left out. */
data class UpdateProjectRequest(
    @field:Size(max = 200)
    val name: String? = null,
    val archived: Boolean? = null,
    /** False switches QA off for the project; true lets it follow its organization again. */
    val qa: Boolean? = null,
)
