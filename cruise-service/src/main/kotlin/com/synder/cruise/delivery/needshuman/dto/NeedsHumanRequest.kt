package com.synder.cruise.delivery.needshuman.dto

import jakarta.validation.constraints.Size

/** A person's answer to a task Cruise stopped for them: their note — for the agent when Cruise goes on — or none. */
data class NeedsHumanRequest(
    @field:Size(max = 2000, message = "A note is at most 2000 characters")
    val comment: String? = null,
)
