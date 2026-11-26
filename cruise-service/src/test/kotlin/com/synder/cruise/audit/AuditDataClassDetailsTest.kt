package com.synder.cruise.audit

import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.audit.repository.AuditLogRepository
import com.synder.cruise.security.dto.ProfileResponse
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.springframework.http.ResponseEntity

/**
 * An answer the audit has no words for is not written into the row as its `toString()`: a data class dumps every field —
 * "ProfileResponse(email=…, firstName=…, roles=[…], …)" — which put a person's data into the log and said nothing about what
 * was done. The row's action says that; a row with no summary shows its action alone.
 */
class AuditDataClassDetailsTest {
    private val aspect = AuditAspect(mock(AuditLogRepository::class.java), ObjectMapper()) { null }

    private data class SomeAnswer(
        val email: String,
        val roles: List<String>,
    )

    @Test
    fun `a data class answer leaves no summary rather than a dump of its fields`() {
        val details = aspect.extractDetails(ResponseEntity.ok(SomeAnswer("dana@acme.example", listOf("ADMIN"))))

        assertThat(details["summary"]).isNull()
        assertThat(details.toString()).doesNotContain("dana@acme.example").doesNotContain("ADMIN")
    }

    @Test
    fun `an own profile answer names whose profile it is and nothing else`() {
        val profile =
            ProfileResponse(
                email = "dana@acme.example",
                firstName = "Dana",
                lastName = "Lee",
                roles = setOf("USER", "ADMIN"),
                authProvider = "GOOGLE",
            )

        val details = aspect.extractDetails(ResponseEntity.ok(profile))

        assertThat(details["summary"]).isEqualTo("Own profile of 'dana@acme.example'")
        assertThat(details.toString()).doesNotContain("ADMIN").doesNotContain("GOOGLE")
    }

    @Test
    fun `no answer at all leaves no summary`() {
        assertThat(aspect.extractDetails(ResponseEntity.noContent().build<Unit>())["summary"]).isNull()
    }
}
