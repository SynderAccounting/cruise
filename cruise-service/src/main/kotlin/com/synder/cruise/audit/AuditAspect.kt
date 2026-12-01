package com.synder.cruise.audit

import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.audit.domain.AuditLog
import com.synder.cruise.audit.domain.AuditOutcome
import com.synder.cruise.audit.repository.AuditLogRepository
import com.synder.cruise.delivery.dto.ChatMessageResponse
import com.synder.cruise.delivery.dto.ChatResponse
import com.synder.cruise.delivery.dto.DeleteDeliveryTaskResult
import com.synder.cruise.delivery.dto.DeliveryTaskResponse
import com.synder.cruise.delivery.dto.MergeConflictsResponse
import com.synder.cruise.delivery.dto.RefreshPrStatusResponse
import com.synder.cruise.security.dto.MemberResponse
import com.synder.cruise.security.dto.ProfileResponse
import com.synder.cruise.security.dto.UserResponse
import com.synder.cruise.settings.dto.SettingsResponse
import com.synder.cruise.tenancy.TenantSource
import mu.KotlinLogging
import org.aspectj.lang.ProceedingJoinPoint
import org.aspectj.lang.annotation.Around
import org.aspectj.lang.annotation.Aspect
import org.aspectj.lang.reflect.MethodSignature
import org.springframework.http.ResponseEntity
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.stereotype.Component

private val logger = KotlinLogging.logger {}

@Aspect
@Component
class AuditAspect(
    private val auditLogRepository: AuditLogRepository,
    private val objectMapper: ObjectMapper,
    private val tenants: TenantSource,
) {
    /**
     * Runs the audited call and writes its row: SUCCESS with what it answered, FAILURE with why it failed. The row never
     * decides the call's outcome — one that cannot be written ([record]) leaves its result, or its exception, as it was.
     */
    @Around("@annotation(com.synder.cruise.audit.Audited)")
    fun audit(joinPoint: ProceedingJoinPoint): Any? {
        val signature = joinPoint.signature as MethodSignature
        val annotation = signature.method.getAnnotation(Audited::class.java)
        val module = annotation.module.ifBlank { signature.declaringType.simpleName }
        val username = SecurityContextHolder.getContext().authentication?.name ?: "anonymous"
        // An audited call files in the organization it runs in. One with no tenant — set by nobody, or a call that runs
        // as nobody: a person in no organization, the platform's administration — has no organization to land in
        // (Tenancy.current() answers none for it), so its row names none: no organization's log is theirs.
        val tenant = tenants.current()?.takeUnless { it.isPlatform }

        // Anything a non-audited path left on this thread would otherwise be taken below and label THIS
        // action, which on a pooled request thread means one action wearing another's description.
        discardStaleNote()

        val result =
            try {
                joinPoint.proceed()
            } catch (e: Throwable) {
                AuditNote.take() // a failed call's note must not survive into the next one on this thread
                AuditNote.takeActor() // and a refused call is its caller's, whoever it would have been for
                // What it was refused on is named all the same: the platform's log of an organization lists its refusals too.
                val target = AuditNote.takeTarget()
                record(annotation.action, username, AuditOutcome.FAILURE) {
                    val details = mapOf("summary" to (e.message ?: "Unknown error"), "warnings" to emptyList<String>())
                    AuditLog(
                        username = username,
                        action = annotation.action,
                        module = module,
                        targetEntity = target?.first,
                        targetId = target?.second,
                        outcome = AuditOutcome.FAILURE,
                        details = toJson(details),
                        orgId = tenant?.orgId,
                        projectId = tenant?.projectId,
                    )
                }
                logger.debug { "Audit: ${annotation.action} by $username — FAILURE: ${e.message}" }
                throw e
            }
        val note = AuditNote.take()
        // A relayed action is the person's whose decision it was ([AuditNote.actingFor]); the note names who relayed it.
        // Only the user changes: the row stays in the request's own organization and project.
        val user = AuditNote.takeActor() ?: username
        val target = AuditNote.takeTarget()
        record(annotation.action, user, AuditOutcome.SUCCESS) {
            AuditLog(
                username = user,
                action = annotation.action,
                module = module,
                targetEntity = target?.first,
                targetId = target?.second,
                outcome = AuditOutcome.SUCCESS,
                details = toJson(extractDetails(result).withNote(note)),
                orgId = tenant?.orgId,
                projectId = tenant?.projectId,
            )
        }
        logger.debug { "Audit: ${annotation.action} by $user — SUCCESS" }
        return result
    }

    /**
     * Saves the row [row] builds for [action] by [user]. An audit row never fails the call it records: one that cannot be
     * built or written — a username longer than its column, the database out of reach — is logged as a warning and lost.
     */
    private fun record(
        action: String,
        user: String,
        outcome: AuditOutcome,
        row: () -> AuditLog,
    ) {
        try {
            auditLogRepository.save(row())
        } catch (e: Exception) {
            logger.warn(e) { "Audit: the $outcome row of '$action' by $user was not written: ${e.message}" }
        }
    }

    /** Drops a note — and a user acted for, and a target — nobody claimed, and returns the note so the discard is observable. */
    internal fun discardStaleNote(): String? {
        AuditNote.takeActor()
        AuditNote.takeTarget()
        return AuditNote.take()
    }

    internal fun extractDetails(result: Any?): Map<String, Any?> {
        val body =
            when (result) {
                is ResponseEntity<*> -> result.body
                else -> result
            }

        return when (body) {
            is SettingsResponse ->
                mapOf(
                    "summary" to "Settings '${body.key}' (${body.category})",
                    "warnings" to emptyList<String>(),
                    "context" to mapOf("key" to body.key, "category" to body.category.name),
                )
            is UserResponse ->
                mapOf(
                    "summary" to "User '${body.email}' [${body.roles.joinToString()}]",
                    "warnings" to emptyList<String>(),
                    "context" to mapOf("email" to body.email, "roles" to body.roles),
                )
            // Who was changed, machine-readable: the summary is the acting code's note — what changed.
            is MemberResponse ->
                mapOf(
                    "summary" to "Member '${body.email}' (${body.orgRole.name.lowercase()})",
                    "warnings" to emptyList<String>(),
                    "context" to mapOf("email" to body.email, "orgRole" to body.orgRole.name),
                )
            // A person's own profile: whose it is. What changed is the acting code's note, which replaces this summary.
            is ProfileResponse ->
                mapOf(
                    "summary" to "Own profile of '${body.email}'",
                    "warnings" to emptyList<String>(),
                    "context" to mapOf("email" to body.email),
                )
            // Every delivery action answers with this, and its toString() spent the 200-character budget on
            // the id and the Jira summary — the audit row said nothing about the task or what happened to it.
            is DeliveryTaskResponse ->
                mapOf(
                    "summary" to "${body.issueKey} — ${body.phase} (${body.phaseStatus})",
                    "warnings" to emptyList<String>(),
                    "context" to
                        mapOf(
                            "issueKey" to body.issueKey,
                            "phase" to body.phase.name,
                            "phaseStatus" to body.phaseStatus.name,
                        ),
                )
            // Deletion answers with what was actually done and what it warned about — that list IS the story.
            is DeleteDeliveryTaskResult ->
                mapOf(
                    "summary" to "${body.issueKey} deleted${if (body.cascade) " (cascade)" else ""}",
                    "warnings" to body.warnings,
                    "context" to
                        mapOfNonNull(
                            "issueKey" to body.issueKey,
                            "cascade" to body.cascade.toString(),
                            "actions" to body.actions.joinToString("; ").ifBlank { null },
                        ),
                )
            // A refresh is judged by where it left the task, plus whatever GitHub refused along the way.
            is RefreshPrStatusResponse -> extractDetails(body.task) + ("warnings" to body.problems)
            // Where the task stands, and what the button did — started for a repository, or found nothing to merge.
            is MergeConflictsResponse -> extractDetails(body.task).let { it + ("summary" to "${it["summary"]} — ${body.message}") }
            is ChatMessageResponse ->
                mapOf(
                    "summary" to "${body.role}: ${preview(body.content)}",
                    "warnings" to emptyList<String>(),
                    "context" to
                        mapOfNonNull(
                            "role" to body.role,
                            "author" to body.author,
                            "phase" to body.phase,
                        ),
                )
            is ChatResponse ->
                mapOf(
                    "summary" to
                        "Chat '${preview(body.title)}' over " +
                        "${body.repoTargets.joinToString().ifBlank { "no repos" }}${if (body.editMode) " — edit mode" else ""}",
                    "warnings" to emptyList<String>(),
                    "context" to
                        mapOfNonNull(
                            "title" to body.title,
                            "repos" to body.repoTargets.joinToString(),
                            "issueKey" to body.issueKey,
                            "createdBy" to body.createdBy,
                            "editMode" to body.editMode.toString(),
                            "messages" to body.messages.size.toString(),
                        ),
                )
            is Map<*, *> ->
                mapOf(
                    "summary" to (body["message"]?.toString() ?: body.entries.firstOrNull()?.let { "${it.key}: ${it.value}" } ?: "OK"),
                    "warnings" to emptyList<String>(),
                )
            // A data class's toString() dumps every field — a person's name, email and roles included — and reads as noise: the
            // row's action says what was done, and a row with no summary shows its action alone. Plain text is kept.
            else ->
                mapOf(
                    "summary" to body?.takeUnless { it::class.isData }?.toString()?.take(200),
                    "warnings" to emptyList<String>(),
                )
        }
    }

    private fun mapOfNonNull(vararg pairs: Pair<String, Any?>): Map<String, Any?> = pairs.filter { it.second != null }.toMap()

    /** One glance-sized line — the full text lives where the action happened, not in the audit row. */
    private fun preview(text: String): String {
        val flat = text.replace(Regex("\\s+"), " ").trim()
        return if (flat.length <= 100) flat else flat.take(97) + "…"
    }

    /**
     * A note from the acting code replaces the derived summary: "full rework ACME-7: core only" is what the
     * log exists for, where a data-class dump of the response is not.
     */
    private fun Map<String, Any?>.withNote(note: String?): Map<String, Any?> = if (note == null) this else this + ("summary" to note)

    private fun toJson(data: Map<String, Any?>): String =
        try {
            objectMapper.writeValueAsString(data).take(2000)
        } catch (_: Exception) {
            "{\"summary\":\"Failed to serialize details\"}"
        }
}
