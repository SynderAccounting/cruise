package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.security.domain.Roles
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatCode
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.springframework.http.HttpStatus
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.core.context.SecurityContextHolder

/**
 * Who may act in the Delivery area: every role but Product Owner on every task, a Product Owner alone up to Review, and
 * somebody with no project role nowhere. One rule for the server's refusal and the page's inert buttons.
 */
class TaskActionPermissionTest {
    private val beforeReview = listOf(DeliveryPhase.RESEARCH, DeliveryPhase.DESIGN, DeliveryPhase.PLAN, DeliveryPhase.IMPLEMENT)
    private val fromReview =
        listOf(DeliveryPhase.REVIEW, DeliveryPhase.PREPARATION, DeliveryPhase.TESTING, DeliveryPhase.TEST_RESULT, DeliveryPhase.DONE)

    @AfterEach
    fun tearDown() = SecurityContextHolder.clearContext()

    @Test
    fun `every acting role acts on any task in any phase, and with no task`() {
        for (role in listOf(Roles.MANAGER, Roles.PROJECT_MANAGER, Roles.LEAD, Roles.DEVELOPER, Roles.QA)) {
            for (phase in DeliveryPhase.entries + listOf(null)) {
                assertThat(TaskActionPermission.refusal(setOf(Roles.USER, role), phase)).describedAs("$role at $phase").isNull()
            }
        }
    }

    @Test
    fun `a Product Owner acts before Review and with no task, and not from Review on`() {
        val owner = setOf(Roles.USER, Roles.PRODUCT_OWNER)

        assertThat(TaskActionPermission.refusal(owner, null)).isNull()
        beforeReview.forEach { assertThat(TaskActionPermission.refusal(owner, it)).describedAs("$it").isNull() }
        fromReview.forEach {
            assertThat(TaskActionPermission.refusal(owner, it)).describedAs("$it").isEqualTo(TaskActionPermission.BEFORE_REVIEW_ONLY)
        }
    }

    /** The Review limit holds only while Product Owner is the one role held: any other gives its own rights. */
    @Test
    fun `a Product Owner who holds another role acts as that role does`() {
        for (other in listOf(Roles.DEVELOPER, Roles.QA, Roles.LEAD, Roles.PROJECT_MANAGER, Roles.MANAGER)) {
            fromReview.forEach {
                assertThat(TaskActionPermission.refusal(setOf(Roles.PRODUCT_OWNER, other), it)).describedAs("$other at $it").isNull()
            }
        }
    }

    @Test
    fun `somebody with no project role only looks, whatever the phase`() {
        for (roles in listOf(emptySet(), setOf(Roles.USER), setOf(Roles.USER, Roles.ADMIN))) {
            for (phase in DeliveryPhase.entries + listOf(null)) {
                assertThat(TaskActionPermission.refusal(roles, phase)).describedAs("$roles at $phase").isEqualTo(TaskActionPermission.VIEW_ONLY)
            }
        }
    }

    @Test
    fun `the caller's refusal is read from the request's roles`() {
        signIn(Roles.PRODUCT_OWNER)
        assertThat(TaskActionPermission.callerRefusal(DeliveryPhase.PLAN)).isNull()
        assertThat(TaskActionPermission.callerRefusal(DeliveryPhase.REVIEW)).isEqualTo(TaskActionPermission.BEFORE_REVIEW_ONLY)

        SecurityContextHolder.clearContext()
        assertThat(TaskActionPermission.callerRefusal(null)).describedAs("nobody signed in").isEqualTo(TaskActionPermission.VIEW_ONLY)
    }

    @Test
    fun `the guard refuses with a 403, the rule's sentence and its code, and lets through whoever may act`() {
        val tasks = mock(DeliveryTaskRepository::class.java)
        val inReview = UUID.randomUUID()
        val inPlan = UUID.randomUUID()
        `when`(tasks.findPhaseById(inReview)).thenReturn(DeliveryPhase.REVIEW)
        `when`(tasks.findPhaseById(inPlan)).thenReturn(DeliveryPhase.PLAN)
        val guard = TaskActionGuard(tasks)

        signIn(Roles.PRODUCT_OWNER)
        assertThatCode { guard.requireMayActOn(inPlan) }.doesNotThrowAnyException()
        assertThatCode { guard.requireMayActInProject() }.doesNotThrowAnyException()
        assertThatThrownBy { guard.requireMayActOn(inReview) }
            .isInstanceOfSatisfying(TaskActionRefusal::class.java) {
                assertThat(it.status).isEqualTo(HttpStatus.FORBIDDEN)
                assertThat(it.code).isEqualTo(TaskActionRefusal.BEFORE_REVIEW_ONLY)
                assertThat(it.message).isEqualTo(TaskActionPermission.BEFORE_REVIEW_ONLY)
            }

        signIn(Roles.USER)
        for (check in listOf({ guard.requireMayActInProject() }, { guard.requireMayActOn(inPlan) }, { guard.requireMayActOn(UUID.randomUUID()) })) {
            assertThatThrownBy { check() }
                .isInstanceOfSatisfying(TaskActionRefusal::class.java) {
                    assertThat(it.status).isEqualTo(HttpStatus.FORBIDDEN)
                    assertThat(it.code).isEqualTo(TaskActionRefusal.VIEW_ONLY)
                    assertThat(it.message).isEqualTo("View only: ask the project's Lead or Project Manager for a role")
                }
        }

        signIn(Roles.DEVELOPER)
        assertThatCode { guard.requireMayActOn(inReview) }.doesNotThrowAnyException()
    }

    private fun signIn(vararg roles: String) {
        SecurityContextHolder.getContext().authentication =
            UsernamePasswordAuthenticationToken("someone@acme.example", "x", roles.map { SimpleGrantedAuthority("ROLE_$it") })
    }
}
