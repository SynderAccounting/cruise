package com.synder.cruise.audit

import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.audit.domain.AuditLog
import com.synder.cruise.audit.domain.AuditOutcome
import com.synder.cruise.audit.repository.AuditLogRepository
import com.synder.cruise.tenancy.Tenant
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
 * An audited call whose caller only relayed someone else's decision — a QA agent pressing Approve for a QA person — is
 * recorded as that person's, so it shows in their own activity, but only when it succeeds, and always in the caller's own
 * organization and project.
 */
class AuditActorTest {
    private val rows = mutableListOf<AuditLog>()
    private val repository = mock(AuditLogRepository::class.java)
    private val tenant = Tenant(UUID.randomUUID(), UUID.randomUUID())
    private val aspect = AuditAspect(repository, ObjectMapper()) { tenant }

    /** What the aspect reads off the audited method: its annotation. */
    private class Endpoint {
        @Audited(action = "approve phase", module = "delivery")
        fun approve(): Any? = null
    }

    @BeforeEach
    fun setUp() {
        `when`(repository.save(ArgumentMatchers.any(AuditLog::class.java))).thenAnswer { call ->
            call.getArgument<AuditLog>(0).also { rows += it }
        }
        SecurityContextHolder.getContext().authentication =
            UsernamePasswordAuthenticationToken("qa-bot", null, listOf(SimpleGrantedAuthority("ROLE_AGENT")))
    }

    @AfterEach
    fun tearDown() {
        SecurityContextHolder.clearContext()
        AuditNote.take()
        AuditNote.takeActor()
    }

    /** The audited call, as the aspect runs it: [body] is the method's own work. */
    private fun call(body: () -> Any?): Any? {
        val signature = mock(MethodSignature::class.java)
        `when`(signature.method).thenReturn(Endpoint::class.java.getDeclaredMethod("approve"))
        `when`(signature.declaringType).thenReturn(Endpoint::class.java)
        val joinPoint = mock(ProceedingJoinPoint::class.java)
        `when`(joinPoint.signature).thenReturn(signature)
        `when`(joinPoint.proceed()).thenAnswer { body() }
        return aspect.audit(joinPoint)
    }

    @Test
    fun `a relayed action is recorded as the person's, in the caller's own organization and project`() {
        call {
            AuditNote.set("Approved TESTING of ACME-77 for Anna Tester (anna@acme.example) through QA agent qa-bot")
            AuditNote.actingFor("anna@acme.example")
            "approved"
        }

        val row = rows.single()
        assertThat(row.username).isEqualTo("anna@acme.example")
        assertThat(row.outcome).isEqualTo(AuditOutcome.SUCCESS)
        assertThat(row.details).contains("Approved TESTING of ACME-77 for Anna Tester (anna@acme.example) through QA agent qa-bot")
        assertThat(row.orgId to row.projectId).isEqualTo(tenant.orgId to tenant.projectId)
        assertThat(AuditNote.takeActor()).describedAs("taken by the row").isNull()
    }

    @Test
    fun `a refused call is its caller's, whoever it would have been for`() {
        assertThatThrownBy {
            call {
                AuditNote.actingFor("anna@acme.example")
                throw IllegalStateException("ACME-77 is RUNNING in TESTING, not waiting for approval")
            }
        }.isInstanceOf(IllegalStateException::class.java)

        val row = rows.single()
        assertThat(row.username).isEqualTo("qa-bot")
        assertThat(row.outcome).isEqualTo(AuditOutcome.FAILURE)
        assertThat(AuditNote.takeActor()).describedAs("nothing left for the next call").isNull()
    }

    @Test
    fun `a person named by a path that was never audited names nobody`() {
        AuditNote.actingFor("mallory@acme.example")

        call { "approved" }

        assertThat(rows.single().username).isEqualTo("qa-bot")
    }

    @Test
    fun `a call that names nobody is its caller's, as it always was`() {
        call { "approved" }

        assertThat(rows.single().username).isEqualTo("qa-bot")
    }
}
