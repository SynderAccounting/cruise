package com.synder.cruise.audit.dto

data class AuditPageResponse(
    val items: List<AuditLogResponse>,
    val totalElements: Long,
    val totalPages: Int,
    val page: Int,
)
