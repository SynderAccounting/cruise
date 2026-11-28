package com.synder.cruise.security.dto

import java.util.UUID

/** The project a person opens: the UI says so whenever a tab opens one ([com.synder.cruise.security.controller.LastProjectController]). */
data class LastProjectRequest(
    val projectId: UUID,
)
