package com.synder.cruise.audit.controller

import com.synder.cruise.audit.domain.AuditOutcome
import com.synder.cruise.audit.dto.AuditPageResponse
import com.synder.cruise.audit.service.AuditService
import java.util.UUID
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

/**
 * The platform's own log: what happened outside every organization — the platform admins' actions,
 * calls of people in no organization, the system's rows that name none. Never an organization's own log, which stays
 * its MANAGERs' at `/api/audit`. A platform ADMIN's alone, and run as nobody, like everything under `/api/admin/`.
 */
@RestController
@RequestMapping("/api/admin/audit")
@PreAuthorize("hasRole('ADMIN')")
class AdminAuditController(
    private val auditService: AuditService,
) {
    @GetMapping
    fun list(
        @RequestParam(required = false) username: String?,
        @RequestParam(required = false) module: String?,
        @RequestParam(required = false) action: String?,
        @RequestParam(required = false) outcome: AuditOutcome?,
        @RequestParam(required = false) organization: UUID?,
        @RequestParam(defaultValue = "0") page: Int,
        @RequestParam(defaultValue = "50") size: Int,
    ): AuditPageResponse = auditService.getPlatformLogs(username, module, action, outcome, organization, page, size)
}
