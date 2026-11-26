package com.synder.cruise.audit.service

import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.audit.AuditNote
import com.synder.cruise.audit.domain.AuditLog
import com.synder.cruise.audit.domain.AuditOutcome
import com.synder.cruise.audit.dto.AuditLogResponse
import com.synder.cruise.audit.dto.AuditPageResponse
import com.synder.cruise.audit.repository.AuditLogRepository
import com.synder.cruise.tenancy.repository.OrganizationRepository
import java.time.Instant
import java.util.UUID
import org.springframework.data.domain.PageRequest
import org.springframework.stereotype.Service

@Service
class AuditService(
    private val auditLogRepository: AuditLogRepository,
    private val objectMapper: ObjectMapper,
    private val organizations: OrganizationRepository,
) {
    /**
     * A MANAGER reads their organization's whole log and may filter it by [username]; everyone else only their own entries,
     * so [callerUsername] overrides whatever username the request asked for. [orgId] keeps every reader to one organization.
     * [outcome] keeps the successes or the failures, [from] the rows since then, and [q] the rows whose author, action or
     * details hold it, in any case. [size] is 1 to [MAX_ORG_PAGE_SIZE] — the page's CSV export reads one page that large.
     */
    fun getAuditLogs(
        isManager: Boolean,
        username: String?,
        callerUsername: String,
        module: String?,
        action: String?,
        page: Int,
        size: Int,
        orgId: UUID? = null,
        outcome: AuditOutcome? = null,
        from: Instant? = null,
        q: String? = null,
    ): AuditPageResponse {
        val effectiveUsername = if (isManager) username else callerUsername
        val pattern =
            q
                ?.trim()
                ?.lowercase()
                ?.takeIf { it.isNotEmpty() }
                ?.let { "%$it%" } ?: ""
        val result =
            auditLogRepository.findFeed(
                effectiveUsername,
                module,
                action,
                orgId,
                outcome,
                from ?: Instant.EPOCH,
                pattern,
                PageRequest.of(page.coerceAtLeast(0), size.coerceIn(1, MAX_ORG_PAGE_SIZE)),
            )

        return AuditPageResponse(
            items = result.content.map { it.toResponse() },
            totalElements = result.totalElements,
            totalPages = result.totalPages,
            page = page,
        )
    }

    /**
     * The platform's own log: the rows of no organization ([AuditLogRepository.findPlatform]) — never an
     * organization's own — newest first, with the name each target organization has now. [organization] keeps the actions
     * taken on that one; [size] is 1 to [MAX_PAGE_SIZE].
     */
    fun getPlatformLogs(
        username: String?,
        module: String?,
        action: String?,
        outcome: AuditOutcome?,
        organization: UUID?,
        page: Int,
        size: Int,
    ): AuditPageResponse {
        val result =
            auditLogRepository.findPlatform(
                username?.trim()?.ifEmpty { null },
                module?.trim()?.ifEmpty { null },
                action?.trim()?.ifEmpty { null },
                outcome,
                organization?.toString(),
                PageRequest.of(page.coerceAtLeast(0), size.coerceIn(1, MAX_PAGE_SIZE)),
            )
        val named = organizationNames(result.content)
        return AuditPageResponse(
            items =
                result.content.map { row ->
                    row.toResponse().copy(targetName = row.targetId?.takeIf { row.targetEntity == AuditNote.ORGANIZATION }?.let(named::get))
                },
            totalElements = result.totalElements,
            totalPages = result.totalPages,
            page = page.coerceAtLeast(0),
        )
    }

    /** The current names of the organizations [rows] target, by id as the rows hold it: one statement for the page. */
    private fun organizationNames(rows: List<AuditLog>): Map<String, String> {
        val ids =
            rows
                .filter { it.targetEntity == AuditNote.ORGANIZATION }
                .mapNotNull { row -> row.targetId?.let { runCatching { UUID.fromString(it) }.getOrNull() } }
                .distinct()
        if (ids.isEmpty()) return emptyMap()
        return organizations.findAllById(ids).associate { it.id.toString() to it.name }
    }

    private fun AuditLog.toResponse(): AuditLogResponse {
        val parsed = parseDetails(details)
        return AuditLogResponse(
            id = id.toString(),
            username = username,
            action = action,
            module = module,
            outcome = outcome.name,
            summary = parsed.summary,
            warnings = parsed.warnings,
            context = parsed.context,
            timestamp = timestamp,
            targetEntity = targetEntity,
            targetId = targetId,
        )
    }

    private fun parseDetails(details: String?): ParsedDetails {
        if (details == null) return ParsedDetails()
        return try {
            val tree = objectMapper.readTree(details)
            ParsedDetails(
                summary = tree["summary"]?.asText(),
                warnings = tree["warnings"]?.map { it.asText() } ?: emptyList(),
                context =
                    tree["context"]?.let {
                        val map = mutableMapOf<String, String>()
                        it.fieldNames().forEach { key -> if (!it[key].isNull) map[key] = it[key].asText() }
                        map.ifEmpty { null }
                    },
            )
        } catch (_: Exception) {
            ParsedDetails(summary = details.take(200))
        }
    }

    private companion object {
        /** The most rows one page of the platform's log answers. */
        const val MAX_PAGE_SIZE = 200

        /** The most rows one page of an organization's log answers: the size of the Audit log page's CSV export. */
        const val MAX_ORG_PAGE_SIZE = 5000
    }

    private data class ParsedDetails(
        val summary: String? = null,
        val warnings: List<String> = emptyList(),
        val context: Map<String, String>? = null,
    )
}
