package com.synder.cruise.audit.controller

import com.synder.cruise.audit.domain.AuditOutcome
import com.synder.cruise.audit.dto.AuditPageResponse
import com.synder.cruise.audit.service.AuditService
import com.synder.cruise.tenancy.TenantContext
import java.time.Instant
import org.springframework.format.annotation.DateTimeFormat
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.core.userdetails.UserDetails
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

@RestController
@RequestMapping("/api/audit")
class AuditController(
    private val auditService: AuditService,
) {
    @GetMapping
    fun getAuditLogs(
        @RequestParam(required = false) username: String?,
        @RequestParam(required = false) module: String?,
        @RequestParam(required = false) action: String?,
        @RequestParam(required = false) outcome: AuditOutcome?,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) from: Instant?,
        @RequestParam(required = false) q: String?,
        @RequestParam(defaultValue = "0") page: Int,
        @RequestParam(defaultValue = "50") size: Int,
        @AuthenticationPrincipal user: UserDetails,
    ): ResponseEntity<AuditPageResponse> {
        val isManager = user.authorities.any { it.authority == "ROLE_MANAGER" }
        return ResponseEntity.ok(
            auditService.getAuditLogs(
                isManager,
                username,
                user.username,
                module,
                action,
                page,
                size,
                TenantContext.get()?.orgId,
                outcome,
                from,
                q,
            ),
        )
    }
}
