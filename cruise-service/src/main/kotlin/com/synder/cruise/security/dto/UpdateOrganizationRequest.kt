package com.synder.cruise.security.dto

import jakarta.validation.constraints.Size

/** Organization settings → Profile: what a manager may change of their organization. Absent fields stay as they are. */
data class UpdateOrganizationRequest(
    @field:Size(max = 200)
    val name: String? = null,
    /** Empty clears it. */
    @field:Size(max = 255)
    val website: String? = null,
)
