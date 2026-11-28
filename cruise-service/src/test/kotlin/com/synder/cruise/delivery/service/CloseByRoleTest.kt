package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.security.domain.Roles
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.core.context.SecurityContextHolder

/** Who may close a task as done, by the project's matrix of roles and phases, and what the matrix accepts. */
class CloseByRoleTest {
    private val settings = mock(DeliverySettingsResolver::class.java)
    private val validator = CloseByRole()

    @AfterEach
    fun tearDown() = SecurityContextHolder.clearContext()

    private fun signIn(vararg roles: String) {
        SecurityContextHolder.getContext().authentication =
            UsernamePasswordAuthenticationToken("someone@acme.example", "x", roles.map { SimpleGrantedAuthority("ROLE_$it") })
    }

    private fun matrix(vararg rows: Pair<String, List<String>>) {
        `when`(settings.getStringListMap(DeliverySettingKeys.CLOSE_BY_ROLE, emptyMap())).thenReturn(rows.toMap())
    }

    @Test
    fun `a role may close in the phases the project lists for it, and not in the others`() {
        matrix(Roles.DEVELOPER to listOf("RESEARCH", "IMPLEMENT"), Roles.QA to listOf("TESTING"))
        signIn(Roles.DEVELOPER)

        assertThat(CloseByRole.callerMay(settings, DeliveryPhase.IMPLEMENT)).isTrue()
        assertThat(CloseByRole.callerMay(settings, DeliveryPhase.REVIEW)).isFalse()
        assertThat(CloseByRole.callerMay(settings, DeliveryPhase.TESTING)).isFalse()

        signIn(Roles.QA)
        assertThat(CloseByRole.callerMay(settings, DeliveryPhase.TESTING)).isTrue()
        assertThat(CloseByRole.callerMay(settings, DeliveryPhase.IMPLEMENT)).isFalse()
    }

    @Test
    fun `a Lead or a Project Manager the matrix does not name may not close`() {
        matrix(Roles.DEVELOPER to listOf("IMPLEMENT"))
        signIn(Roles.LEAD, Roles.PROJECT_MANAGER)

        assertThat(CloseByRole.callerMay(settings, DeliveryPhase.IMPLEMENT)).isFalse()
    }

    @Test
    fun `unset, nobody but the organization's manager may — who always may`() {
        matrix()
        signIn(Roles.LEAD, Roles.PROJECT_MANAGER, Roles.DEVELOPER, Roles.QA)
        assertThat(CloseByRole.callerMay(settings, DeliveryPhase.REVIEW)).isFalse()

        signIn(Roles.MANAGER)
        DeliveryPhase.entries.filter { it != DeliveryPhase.DONE }.forEach { assertThat(CloseByRole.callerMay(settings, it)).isTrue() }
        assertThat(CloseByRole.callerMay(settings, DeliveryPhase.DONE)).isFalse()
    }

    @Test
    fun `the setting is saved with its roles and phases in their own order, each once`() {
        val saved = validator.validate(DeliverySettingKeys.CLOSE_BY_ROLE, """{"lead": ["testing", "RESEARCH", "TESTING"], "DEVELOPER": []}""")

        assertThat(saved).isEqualTo("""{"DEVELOPER":[],"LEAD":["RESEARCH","TESTING"]}""")
        assertThat(validator.validate(DeliverySettingKeys.CLOSE_BY_ROLE, "")).isEqualTo("")
        assertThat(validator.validate(DeliverySettingKeys.BASE_BRANCH, "{not json")).isEqualTo("{not json")
    }

    @Test
    fun `an unknown role is refused, naming the roles there are`() {
        val e = assertThrows<IllegalArgumentException> { validator.validate(DeliverySettingKeys.CLOSE_BY_ROLE, """{"MANAGER": ["REVIEW"]}""") }

        assertThat(e.message).contains("\"MANAGER\" is not a role that may close a task").contains("DEVELOPER, QA, LEAD, PROJECT_MANAGER")
    }

    @Test
    fun `an unknown phase is refused, naming the phases there are — Done among none`() {
        val e = assertThrows<IllegalArgumentException> { validator.validate(DeliverySettingKeys.CLOSE_BY_ROLE, """{"LEAD": ["DONE"]}""") }

        assertThat(e.message).contains("\"DONE\" is not a phase a task can be closed in").contains("TEST_RESULT")
    }

    @Test
    fun `a value that is no object of lists is refused`() {
        assertThrows<IllegalArgumentException> { validator.validate(DeliverySettingKeys.CLOSE_BY_ROLE, """["LEAD"]""") }
        assertThrows<IllegalArgumentException> { validator.validate(DeliverySettingKeys.CLOSE_BY_ROLE, """{"LEAD": "REVIEW"}""") }
    }
}
