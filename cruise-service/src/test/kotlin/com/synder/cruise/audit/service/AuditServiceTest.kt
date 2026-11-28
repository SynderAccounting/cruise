package com.synder.cruise.audit.service

import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.audit.domain.AuditLog
import com.synder.cruise.audit.repository.AuditLogRepository
import com.synder.cruise.tenancy.repository.OrganizationRepository
import java.time.Instant
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers
import org.mockito.Mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.quality.Strictness
import org.springframework.data.domain.PageImpl
import org.springframework.data.domain.Pageable

/** The audit log: ADMIN reads everything and may filter by user; everyone else sees only their own entries. */
@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class AuditServiceTest {
    @Mock lateinit var repository: AuditLogRepository

    @Mock lateinit var organizations: OrganizationRepository

    private lateinit var auditService: AuditService

    private fun anyPageable(): Pageable = ArgumentMatchers.any(Pageable::class.java) ?: Pageable.unpaged()

    private fun anyInstant(): Instant = ArgumentMatchers.any(Instant::class.java) ?: Instant.EPOCH

    @BeforeEach
    fun setUp() {
        auditService = AuditService(repository, ObjectMapper(), organizations)
        `when`(
            repository.findFeed(
                ArgumentMatchers.any(),
                ArgumentMatchers.any(),
                ArgumentMatchers.any(),
                ArgumentMatchers.any(),
                ArgumentMatchers.any(),
                anyInstant(),
                ArgumentMatchers.anyString(),
                anyPageable(),
            ),
        ).thenReturn(
            PageImpl(listOf(AuditLog(username = "me@acme.example", action = "start phase", module = "delivery", timestamp = Instant.now()))),
        )
    }

    private fun capturedUsername(): String? {
        val captor = ArgumentCaptor.forClass(String::class.java)
        verify(repository).findFeed(
            captor.capture(),
            ArgumentMatchers.any(),
            ArgumentMatchers.any(),
            ArgumentMatchers.any(),
            ArgumentMatchers.any(),
            anyInstant(),
            ArgumentMatchers.anyString(),
            anyPageable(),
        )
        return captor.value
    }

    @Test
    fun `a regular user only ever reads their own entries`() {
        auditService.getAuditLogs(
            isManager = false,
            username = null,
            callerUsername = "me@acme.example",
            module = null,
            action = null,
            page = 0,
            size = 50,
        )

        assertEquals("me@acme.example", capturedUsername())
    }

    @Test
    fun `a regular user cannot read a colleague by passing username`() {
        auditService.getAuditLogs(
            isManager = false,
            username = "colleague@acme.example",
            callerUsername = "me@acme.example",
            module = null,
            action = null,
            page = 0,
            size = 50,
        )

        assertEquals("me@acme.example", capturedUsername(), "the requested username is ignored for non-admins")
    }

    @Test
    fun `a manager reads the whole log by default`() {
        auditService.getAuditLogs(
            isManager = true,
            username = null,
            callerUsername = "boss@acme.example",
            module = null,
            action = null,
            page = 0,
            size = 50,
        )

        assertEquals(null, capturedUsername(), "no username filter — the full log")
    }

    @Test
    fun `a manager can filter the log by user`() {
        auditService.getAuditLogs(
            isManager = true,
            username = "colleague@acme.example",
            callerUsername = "boss@acme.example",
            module = null,
            action = null,
            page = 0,
            size = 50,
        )

        assertEquals("colleague@acme.example", capturedUsername())
    }
}
