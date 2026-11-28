package com.synder.cruise.security.service

import com.synder.cruise.security.domain.AuthProvider
import java.time.Instant
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** The People page's guards, each answering the refusal the action would meet, or none. */
class PersonGuardsTest {
    /** The organization [account] puts a person in. */
    private val acme = UUID.randomUUID()

    private fun account(
        admin: Boolean = false,
        demo: Boolean = false,
        enabled: Boolean = true,
        manager: Boolean = false,
        inOrganization: Boolean = true,
        provider: AuthProvider = AuthProvider.GOOGLE,
        verifiedAt: Instant? = null,
    ) = AdminPeopleService.Account(
        id = UUID.randomUUID(),
        email = "pat@acme.example",
        firstName = "Pat",
        lastName = null,
        provider = provider,
        emailVerifiedAt = verifiedAt,
        enabled = enabled,
        createdAt = null,
        lastSeenAt = null,
        platformAdmin = admin,
        demo = demo,
        memberships =
            if (inOrganization) {
                listOf(
                    AdminPeopleService.AccountMembership(
                        orgId = acme,
                        name = "Acme",
                        status = "ACTIVE",
                        closesWithLastMember = true,
                        manager = manager,
                    ),
                )
            } else {
                emptyList()
            },
    )

    private fun standing(
        admins: Long = 2,
        managers: Long = 2,
        members: Long = 3,
    ) = PersonGuards.Standing(
        enabledAdmins = admins,
        perOrganization =
            mapOf(acme to PersonGuards.OrgStanding(enabledManagers = managers, members = members)),
    )

    @Test
    fun `the last enabled platform admin is neither disabled, removed nor deleted`() {
        val last = account(admin = true)

        assertThat(PersonGuards.disable(last, self = false, standing(admins = 1))?.code).isEqualTo(AdminRefusal.LAST_ADMIN)
        assertThat(PersonGuards.removeAdmin(last, standing(admins = 1))?.code).isEqualTo(AdminRefusal.LAST_ADMIN)
        assertThat(PersonGuards.delete(last, self = false, standing(admins = 1))?.code).isEqualTo(AdminRefusal.LAST_ADMIN)
        assertThat(PersonGuards.removeAdmin(last, standing(admins = 2))).describedAs("another stays").isNull()
        assertThat(PersonGuards.removeAdmin(account(admin = true, enabled = false), standing(admins = 1)))
            .describedAs("a disabled admin does not count")
            .isNull()
    }

    @Test
    fun `one's own account is neither disabled nor deleted, before anything else`() {
        val own = account(admin = true)

        assertThat(PersonGuards.disable(own, self = true, standing(admins = 1))?.code).isEqualTo(AdminRefusal.SELF)
        assertThat(PersonGuards.delete(own, self = true, standing(admins = 1))?.code).isEqualTo(AdminRefusal.SELF)
    }

    @Test
    fun `an organization's only enabled manager is kept while others are in it, not when they are alone`() {
        val manager = account(manager = true)

        assertThat(PersonGuards.disable(manager, self = false, standing(managers = 1, members = 2))?.code).isEqualTo(AdminRefusal.LAST_MANAGER)
        assertThat(PersonGuards.delete(manager, self = false, standing(managers = 1, members = 2))?.message)
            .isEqualTo(
                "pat@acme.example is the only enabled manager of Acme, which has other members: make someone else its manager first, " +
                    "or suspend the organization.",
            )
        assertThat(PersonGuards.delete(manager, self = false, standing(managers = 1, members = 1))).describedAs("alone: it closes").isNull()
        assertThat(PersonGuards.delete(manager, self = false, standing(managers = 2, members = 2))).isNull()
        assertThat(PersonGuards.delete(account(), self = false, standing(managers = 1, members = 2))).describedAs("not a manager").isNull()
    }

    @Test
    fun `a platform admin is made only of an enabled account whose address is verified`() {
        assertThat(PersonGuards.makeAdmin(account(enabled = false))?.code).isEqualTo(AdminRefusal.DISABLED)
        assertThat(PersonGuards.makeAdmin(account(provider = AuthProvider.LOCAL))?.code).isEqualTo(AdminRefusal.NOT_VERIFIED)
        assertThat(PersonGuards.makeAdmin(account(provider = AuthProvider.LOCAL, verifiedAt = Instant.now()))).isNull()
        assertThat(PersonGuards.makeAdmin(account(inOrganization = false))).isNull()
    }

    @Test
    fun `a demo account is never made a platform admin, nor a platform admin a demo account`() {
        assertThat(PersonGuards.makeAdmin(account(demo = true))?.code).isEqualTo(AdminRefusal.DEMO)
        assertThat(PersonGuards.makeDemo(account(admin = true))?.message)
            .isEqualTo("pat@acme.example is a platform admin: a demo account can't be one.")
        assertThat(PersonGuards.makeDemo(account())).isNull()
        assertThat(PersonGuards.makeDemo(account(inOrganization = false))).describedAs("in no organization yet").isNull()
    }
}
