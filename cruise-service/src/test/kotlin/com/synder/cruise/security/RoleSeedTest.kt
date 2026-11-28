package com.synder.cruise.security

import com.synder.cruise.security.domain.Roles
import com.synder.cruise.security.repository.RoleRepository
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.context.ActiveProfiles

/**
 * Roles live in a table, so a role the code checks for but nobody seeded can never be held by anyone —
 * which is what `hasRole('LEAD')` in the chat edit mode had been doing since it was written.
 */
@SpringBootTest
@ActiveProfiles("test")
@Tag("integration")
class RoleSeedTest {
    @Autowired
    lateinit var roleRepository: RoleRepository

    @Test
    fun `every role the portal knows about is grantable`() {
        val seeded = roleRepository.findAll().map { it.name }

        assertThat(seeded).contains(Roles.ADMIN, Roles.LEAD, Roles.USER, Roles.DEVELOPER, Roles.QA, Roles.MANAGER, Roles.PROJECT_MANAGER)
    }

    /** USER is the baseline every account keeps, including the one Google logins are created with. */
    @Test
    fun `USER is still there — DEVELOPER was added beside it, not over it`() {
        assertThat(roleRepository.findByName(Roles.USER)).isNotNull()
        assertThat(roleRepository.findByName(Roles.DEVELOPER)).isNotNull()
    }
}
