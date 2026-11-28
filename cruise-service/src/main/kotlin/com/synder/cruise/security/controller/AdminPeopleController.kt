package com.synder.cruise.security.controller

import com.synder.cruise.security.dto.AdminAccountDeleted
import com.synder.cruise.security.dto.AdminDemoRequest
import com.synder.cruise.security.dto.AdminEnabledRequest
import com.synder.cruise.security.dto.AdminPeoplePage
import com.synder.cruise.security.dto.AdminPerson
import com.synder.cruise.security.dto.AdminPlatformAdminRequest
import com.synder.cruise.security.service.AdminPeopleService
import com.synder.cruise.security.service.AdminPeopleWrites
import java.util.UUID
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

/**
 * The platform admin panel's People page: every account on the platform, across all
 * organizations, and the actions on one — each audited ([AdminPeopleWrites]). A platform ADMIN's alone, run as nobody like
 * everything under `/api/admin/`.
 */
@RestController
@RequestMapping("/api/admin/people")
@PreAuthorize("hasRole('ADMIN')")
class AdminPeopleController(
    private val adminPeopleService: AdminPeopleService,
    private val writes: AdminPeopleWrites,
) {
    /** One page: [q] a part of the address or name, [org] an organization's id or `none`, [admins] and [disabled] only those. */
    @GetMapping
    fun list(
        @RequestParam(required = false) q: String?,
        @RequestParam(required = false) org: String?,
        @RequestParam(defaultValue = "false") admins: Boolean,
        @RequestParam(defaultValue = "false") disabled: Boolean,
        @RequestParam(defaultValue = "0") page: Int,
        @RequestParam(defaultValue = "50") size: Int,
    ): AdminPeoplePage = adminPeopleService.list(q, org, admins, disabled, page, size)

    /** Enables or disables the account: 409 `SELF`, `LAST_ADMIN`, `LAST_MANAGER`. */
    @PutMapping("/{id}/enabled")
    fun setEnabled(
        @PathVariable id: UUID,
        @RequestBody request: AdminEnabledRequest,
    ): AdminPerson {
        val enabled = requireNotNull(request.enabled) { "enabled is true or false" }
        return if (enabled) writes.enable(id) else writes.disable(id)
    }

    /**
     * Makes the account a platform admin — `confirm` its email: 400 `CONFIRMATION_MISMATCH`, 409 `DISABLED`, `NOT_VERIFIED` —
     * or takes the role away: 409 `LAST_ADMIN`.
     */
    @PutMapping("/{id}/platform-admin")
    fun setPlatformAdmin(
        @PathVariable id: UUID,
        @RequestBody request: AdminPlatformAdminRequest,
    ): AdminPerson {
        val admin = requireNotNull(request.admin) { "admin is true or false" }
        return if (admin) writes.grantPlatformAdmin(id, request.confirm) else writes.revokePlatformAdmin(id)
    }

    /** Makes the account a demo account, or takes the role away: 409 `PLATFORM_ADMIN` for a platform admin's. */
    @PutMapping("/{id}/demo")
    fun setDemo(
        @PathVariable id: UUID,
        @RequestBody request: AdminDemoRequest,
    ): AdminPerson {
        val demo = requireNotNull(request.demo) { "demo is true or false" }
        return if (demo) writes.grantDemo(id) else writes.revokeDemo(id)
    }

    /** Deletes the account, [confirm] its email: 400 `CONFIRMATION_MISMATCH`, 404, 409 `SELF`, `LAST_ADMIN`, `LAST_MANAGER`. */
    @DeleteMapping("/{id}")
    fun delete(
        @PathVariable id: UUID,
        @RequestParam(required = false) confirm: String?,
    ): AdminAccountDeleted = writes.deleteAccount(id, confirm)
}
