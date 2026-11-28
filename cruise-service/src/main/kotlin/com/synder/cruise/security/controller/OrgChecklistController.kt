package com.synder.cruise.security.controller

import com.synder.cruise.security.dto.ChecklistResponse
import com.synder.cruise.security.service.OrgChecklistService
import com.synder.cruise.tenancy.TenantContext
import org.springframework.security.access.AccessDeniedException
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/**
 * Get started: the caller's organization's checklist — the request's tenant names it, never the client — for its
 * MANAGERs only. The page names no project, so the request runs in the person's fallback project ([OrgChecklistService]).
 */
@RestController
@RequestMapping("/api/org/checklist")
@PreAuthorize("hasRole('MANAGER')")
class OrgChecklistController(
    private val orgChecklistService: OrgChecklistService,
) {
    @GetMapping
    fun get(): ChecklistResponse {
        val tenant = TenantContext.get()?.takeUnless { it.isPlatform } ?: throw AccessDeniedException("You are not a member of any organization")
        return orgChecklistService.of(tenant)
    }
}
