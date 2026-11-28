package com.synder.cruise.security.service

import com.synder.cruise.audit.Audited
import com.synder.cruise.security.dto.AdminAccountDeleted
import com.synder.cruise.security.dto.AdminPerson
import java.util.UUID
import org.springframework.stereotype.Component

/**
 * The People page's actions, one audited action each in the platform's own log — module `platform`, no
 * organization: the request runs as nobody — whose note names the account and whose target is its organization when it has
 * one, refusals included. Its own bean, so the audit wraps the committed change ([AdminPeopleService]'s transactions), and one
 * endpoint's two directions are two actions.
 */
@Component
class AdminPeopleWrites(
    private val adminPeopleService: AdminPeopleService,
) {
    @Audited(action = "disable-account", module = "platform")
    fun disable(id: UUID): AdminPerson = adminPeopleService.setEnabled(id, enabled = false)

    @Audited(action = "enable-account", module = "platform")
    fun enable(id: UUID): AdminPerson = adminPeopleService.setEnabled(id, enabled = true)

    @Audited(action = "grant-platform-admin", module = "platform")
    fun grantPlatformAdmin(
        id: UUID,
        confirm: String?,
    ): AdminPerson = adminPeopleService.setPlatformAdmin(id, admin = true, confirm = confirm)

    @Audited(action = "revoke-platform-admin", module = "platform")
    fun revokePlatformAdmin(id: UUID): AdminPerson = adminPeopleService.setPlatformAdmin(id, admin = false, confirm = null)

    @Audited(action = "grant-demo-account", module = "platform")
    fun grantDemo(id: UUID): AdminPerson = adminPeopleService.setDemo(id, demo = true)

    @Audited(action = "revoke-demo-account", module = "platform")
    fun revokeDemo(id: UUID): AdminPerson = adminPeopleService.setDemo(id, demo = false)

    @Audited(action = "delete-account", module = "platform")
    fun deleteAccount(
        id: UUID,
        confirm: String?,
    ): AdminAccountDeleted = adminPeopleService.deleteAccount(id, confirm)
}
