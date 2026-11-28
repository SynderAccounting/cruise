package com.synder.cruise.delivery.dto

import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size

/** Duplicate of… on a task's card: the key of the task that is this work. */
data class DuplicateOfRequest(
    @field:NotBlank(message = "Name the task this one duplicates")
    @field:Size(max = 40, message = "40 characters at most")
    val key: String,
)
