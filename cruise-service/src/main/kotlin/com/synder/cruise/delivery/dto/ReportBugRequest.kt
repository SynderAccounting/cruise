package com.synder.cruise.delivery.dto

import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size

/** Report bug on the card of a task made in Cruise in a QA phase. */
data class ReportBugRequest(
    @field:NotBlank(message = "A bug needs a title")
    @field:Size(max = 500, message = "A title of 500 characters at most")
    val title: String,
    @field:Size(max = 50_000, message = "A description of 50,000 characters at most")
    val description: String? = null,
)
