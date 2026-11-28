package com.synder.cruise.audit.dto

import java.time.Instant

data class AuditLogResponse(
    val id: String,
    val username: String,
    val action: String,
    val module: String?,
    val outcome: String,
    val summary: String?,
    val warnings: List<String>,
    val context: Map<String, String>?,
    val timestamp: Instant,
    /** What the action was taken on ([com.synder.cruise.audit.AuditNote.target]): "organization" for a platform admin's. */
    val targetEntity: String? = null,
    val targetId: String? = null,
    /** The target organization's name as it is now — the platform's log alone looks it up; null when it is gone. */
    val targetName: String? = null,
)
