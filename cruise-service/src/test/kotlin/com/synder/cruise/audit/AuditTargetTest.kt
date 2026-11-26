package com.synder.cruise.audit

import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.audit.domain.AuditLog
import com.synder.cruise.audit.domain.AuditOutcome
import com.synder.cruise.audit.repository.AuditLogRepository
import java.util.UUID
import org.aspectj.lang.ProceedingJoinPoint
import org.aspectj.lang.reflect.MethodSignature
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.core.context.SecurityContextHolder

/**
 * What an audited call acted on ([AuditNote.target]) lands in the row's `target_entity` and `target_id` whatever its
 * outcome, and never in the next call's row on the same thread.
 */
class AuditTargetTest {
    private val rows = mutableListOf<AuditLog>()
    private val repository = mock(AuditLogRepository::class.java)
    private val aspect = AuditAspect(repository, ObjectMapper()) { null }
    private val organization = UUID.randomUUID()

    /** What the aspect reads off the audited method: its annotation. */
    private class Endpoint {
        @Audited(action = "suspend-organization", module = "platform")
        fun suspend(): Any? = null
    }

    @BeforeEach
    fun setUp() {
        `when`(repository.save(ArgumentMatchers.any(AuditLog::class.java))).thenAnswer { call ->
            call.getArgument<AuditLog>(0).also { rows += it }
        }
        SecurityContextHolder.getContext().authentication =
            UsernamePasswordAuthenticationToken("ada@platform.example", null, listOf(SimpleGrantedAuthority("ROLE_ADMIN")))
    }

    @AfterEach
    fun tearDown() {
        SecurityContextHolder.clearContext()
        AuditNote.take()
        AuditNote.takeTarget()
    }

    private fun call(body: () -> Any?): Any? {
        val signature = mock(MethodSignature::class.java)
        `when`(signature.method).thenReturn(Endpoint::class.java.getDeclaredMethod("suspend"))
        `when`(signature.declaringType).thenReturn(Endpoint::class.java)
        val joinPoint = mock(ProceedingJoinPoint::class.java)
        `when`(joinPoint.signature).thenReturn(signature)
        `when`(joinPoint.proceed()).thenAnswer { body() }
        return aspect.audit(joinPoint)
    }

    @Test
    fun `a successful call's row names its target, and the next call's row none`() {
        call {
            AuditNote.target(AuditNote.ORGANIZATION, organization)
            "suspended"
        }
        call { "nothing named" }

        assertThat(rows.map { it.targetEntity to it.targetId })
            .containsExactly(AuditNote.ORGANIZATION to organization.toString(), null to null)
        assertThat(rows.first().orgId).describedAs("the platform's own row").isNull()
    }

    @Test
    fun `a refused call's row names its target too, and leaves nothing for the next call`() {
        assertThatThrownBy {
            call {
                AuditNote.target(AuditNote.ORGANIZATION, organization)
                throw IllegalStateException("Globex is not suspended")
            }
        }.isInstanceOf(IllegalStateException::class.java)

        val row = rows.single()
        assertThat(row.outcome).isEqualTo(AuditOutcome.FAILURE)
        assertThat(row.targetEntity to row.targetId).isEqualTo(AuditNote.ORGANIZATION to organization.toString())
        assertThat(AuditNote.takeTarget()).describedAs("cleared after a failure").isNull()
    }

    @Test
    fun `a target a path that was never audited left is discarded, not given to the next action`() {
        AuditNote.target(AuditNote.ORGANIZATION, organization)

        call { "not about it" }

        assertThat(rows.single().targetEntity).isNull()
        assertThat(rows.single().targetId).isNull()
    }
}
