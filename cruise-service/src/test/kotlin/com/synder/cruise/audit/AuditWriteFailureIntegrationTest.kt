package com.synder.cruise.audit

import com.synder.cruise.audit.repository.AuditLogRepository
import org.aspectj.lang.ProceedingJoinPoint
import org.aspectj.lang.reflect.MethodSignature
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.test.context.ActiveProfiles

/**
 * An audited action whose audit row the database refuses — here an email longer than the 100 characters `audit_logs.username`
 * holds — keeps its own outcome: the result it answered, or the exception it failed with. The row is lost, and a warning says so.
 */
@SpringBootTest(properties = ["spring.quartz.auto-startup=false"])
@ActiveProfiles("test")
@Tag("integration")
class AuditWriteFailureIntegrationTest {
    @Autowired lateinit var aspect: AuditAspect

    @Autowired lateinit var logs: AuditLogRepository

    private val overLongEmail = "a".repeat(110) + "@acme.example"

    /** What the aspect reads off the audited method: its annotation. */
    private class Endpoint {
        @Audited(action = "audit-write-failure-test", module = "test")
        fun act(): Any? = null
    }

    @BeforeEach
    fun signIn() {
        SecurityContextHolder.getContext().authentication = UsernamePasswordAuthenticationToken(overLongEmail, null, emptyList())
    }

    @AfterEach
    fun tearDown() {
        SecurityContextHolder.clearContext()
        logs.deleteAll(logs.findAll().filter { it.action == "audit-write-failure-test" })
    }

    /** The audited call, as the aspect runs it around the real repository: [body] is the method's own work. */
    private fun call(body: () -> Any?): Any? {
        val signature = mock(MethodSignature::class.java)
        `when`(signature.method).thenReturn(Endpoint::class.java.getDeclaredMethod("act"))
        `when`(signature.declaringType).thenReturn(Endpoint::class.java)
        val joinPoint = mock(ProceedingJoinPoint::class.java)
        `when`(joinPoint.signature).thenReturn(signature)
        `when`(joinPoint.proceed()).thenAnswer { body() }
        return aspect.audit(joinPoint)
    }

    @Test
    fun `an action whose audit row is refused still answers with its result`() {
        assertThat(call { "done" }).isEqualTo("done")
        assertThat(logs.findAll().filter { it.action == "audit-write-failure-test" }).isEmpty()
    }

    @Test
    fun `an action that failed still fails with its own exception when its audit row is refused`() {
        assertThatThrownBy { call { throw IllegalStateException("ACME-7 is RUNNING in TESTING, not waiting for approval") } }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessage("ACME-7 is RUNNING in TESTING, not waiting for approval")
    }
}
