package com.synder.cruise.security.dto

import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size

/** A new project: its name, and its key — its address, `/p/{key}`, which never changes. */
data class CreateProjectRequest(
    @field:NotBlank
    @field:Size(max = 200)
    val name: String,
    @field:NotBlank
    @field:Size(max = 40)
    val key: String,
)
