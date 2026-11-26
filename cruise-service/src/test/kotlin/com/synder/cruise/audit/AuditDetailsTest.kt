package com.synder.cruise.audit

import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.audit.repository.AuditLogRepository
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.dto.ChatMessageResponse
import com.synder.cruise.delivery.dto.ChatResponse
import com.synder.cruise.delivery.dto.DeleteDeliveryTaskResult
import com.synder.cruise.delivery.dto.DeliveryTaskResponse
import com.synder.cruise.delivery.dto.MergeConflictsResponse
import com.synder.cruise.delivery.dto.RefreshPrStatusResponse
import com.synder.cruise.security.dto.MemberResponse
import com.synder.cruise.security.dto.OrgRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.quality.Strictness
import org.springframework.http.ResponseEntity

/**
 * What the Audit page ends up showing for one action.
 *
 * Every delivery action used to land there as a truncated `toString()` of its response — "DeliveryTaskResponse
 * (id=30ef…, issueKey=ACME-758, summary=[Dashboard] Transaction with status …" — which ran out of its 200
 * characters before reaching the phase, let alone saying what the action did. An audit trail nobody can read
 * answers no questions.
 */
@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class AuditDetailsTest {
    @Mock lateinit var auditLogRepository: AuditLogRepository

    private val aspect by lazy { AuditAspect(auditLogRepository, ObjectMapper()) { null } }

    @AfterEach
    fun clearNote() {
        AuditNote.take()
    }

    private fun task(
        issueKey: String = "ACME-758",
        phase: DeliveryPhase = DeliveryPhase.TESTING,
        phaseStatus: PhaseStatus = PhaseStatus.WAITING_APPROVAL,
    ) = DeliveryTaskResponse(
        id = "30ef9794-fd20-4286-9672-c0497290b1a3",
        issueKey = issueKey,
        summary = "[Dashboard] Transaction with status \"Rule failed\" not shown in \"Overview\" tab",
        phase = phase,
        phaseStatus = phaseStatus,
        startedBy = "kate@acme.example",
        startedAt = null,
        completedAt = null,
        createdAt = null,
        jiraStatus = "In Testing",
        testServer = null,
        testServerUrl = null,
        source = com.synder.cruise.delivery.domain.TaskSource.JIRA,
        currentRepoIndex = 0,
        queued = false,
        queuedAt = null,
    )

    @Test
    fun `a delivery action reads as the task and where it now stands`() {
        val details = aspect.extractDetails(ResponseEntity.ok(task()))

        val summary = details["summary"] as String
        assertThat(summary).contains("ACME-758", "TESTING", "WAITING_APPROVAL")
        assertThat(summary).doesNotContain("DeliveryTaskResponse")
        assertThat(summary).doesNotContain("Rule failed")
        assertThat(summary.length).isLessThan(120)
    }

    @Test
    fun `the issue key and phase are also machine-readable, for filtering`() {
        val details = aspect.extractDetails(ResponseEntity.ok(task(issueKey = "ACME-7", phase = DeliveryPhase.IMPLEMENT)))

        @Suppress("UNCHECKED_CAST")
        val context = details["context"] as Map<String, Any?>
        assertThat(context["issueKey"]).isEqualTo("ACME-7")
        assertThat(context["phase"]).isEqualTo("IMPLEMENT")
    }

    /** A note from the acting code wins: it knows the FROM of a transition, which the response cannot show. */
    @Test
    fun `a note from the acting code replaces the derived summary`() {
        AuditNote.set("ACME-758: QA approved, QA → DONE")

        val details = aspect.extractDetails(ResponseEntity.ok(task())).let { it + ("summary" to AuditNote.take()!!) }

        assertThat(details["summary"]).isEqualTo("ACME-758: QA approved, QA → DONE")
    }

    @Test
    fun `an unrecognised body still falls back to something rather than nothing`() {
        val details = aspect.extractDetails(ResponseEntity.ok("plain text"))

        assertThat(details["summary"]).isEqualTo("plain text")
    }

    /**
     * A note left behind by a path that was never audited would otherwise label the NEXT audited action on
     * that thread — pooled request threads make that a real mix-up, not a theoretical one.
     */
    @Test
    fun `a stale note is discarded rather than attached to the next action`() {
        AuditNote.set("left over from something else")

        assertThat(aspect.discardStaleNote()).isEqualTo("left over from something else")
        assertThat(AuditNote.take()).isNull()
    }

    /** "DeleteDeliveryTaskResult(issueKey=ACME-705, cascade=false, actions=[…])" is a dump, not a story. */
    @Test
    fun `a deletion reads as what was deleted and what was done about it`() {
        val details =
            aspect.extractDetails(
                DeleteDeliveryTaskResult(
                    issueKey = "ACME-705",
                    cascade = false,
                    actions = listOf("Deleted task from database"),
                    warnings = listOf("PR #12 left open"),
                ),
            )

        assertThat(details["summary"]).isEqualTo("ACME-705 deleted")
        assertThat(details["warnings"]).isEqualTo(listOf("PR #12 left open"))

        @Suppress("UNCHECKED_CAST")
        val context = details["context"] as Map<String, Any?>
        assertThat(context["actions"]).isEqualTo("Deleted task from database")
        assertThat(context["cascade"]).isEqualTo("false")
    }

    @Test
    fun `a pull-request refresh reads as the task's resulting state, with refusals as warnings`() {
        val details = aspect.extractDetails(RefreshPrStatusResponse(task = task(), problems = listOf("backend: token refused")))

        assertThat(details["summary"] as String).contains("ACME-758", "TESTING")
        assertThat(details["warnings"]).isEqualTo(listOf("backend: token refused"))
    }

    @Test
    fun `a merge-conflicts answer reads as the task's state plus what the button did`() {
        val details = aspect.extractDetails(MergeConflictsResponse(started = true, message = "Merge session started for core PR #7", task = task()))

        assertThat(details["summary"] as String).contains("ACME-758", "Merge session started for core PR #7")
    }

    @Test
    fun `a chat message reads as who said what`() {
        val details = aspect.extractDetails(message("Why   does\nthe sync skip labels?"))

        assertThat(details["summary"]).isEqualTo("USER: Why does the sync skip labels?")

        @Suppress("UNCHECKED_CAST")
        val context = details["context"] as Map<String, Any?>
        assertThat(context["author"]).isEqualTo("kate@acme.example")
    }

    @Test
    fun `a long chat message is previewed, not dumped`() {
        val details = aspect.extractDetails(message("x".repeat(500)))

        assertThat((details["summary"] as String).length).isLessThan(120)
    }

    @Test
    fun `a chat reads as its title, repositories and mode`() {
        val details =
            aspect.extractDetails(
                ChatResponse(
                    id = "c-1",
                    taskId = null,
                    issueKey = null,
                    createdBy = "kate@acme.example",
                    title = "Label sync idea",
                    repoTargets = listOf("backend", "accounting"),
                    turnStatus = "IDLE",
                    status = "ACTIVE",
                    editMode = true,
                    messages = emptyList(),
                ),
            )

        assertThat(details["summary"]).isEqualTo("Chat 'Label sync idea' over backend, accounting — edit mode")

        @Suppress("UNCHECKED_CAST")
        val context = details["context"] as Map<String, Any?>
        assertThat(context["repos"]).isEqualTo("backend, accounting")
        assertThat(context).doesNotContainKey("issueKey")
    }

    /** Who was changed, machine-readable; what changed is the acting code's note, which replaces the summary. */
    @Test
    fun `a member answer is recorded by the person's email and organization role`() {
        val member =
            MemberResponse(
                userId = "7f3b0c4e-2a51-4d7e-9c1a-0b6f5d2e8a11",
                email = "dana@acme.example",
                firstName = "Dana",
                lastName = "Lee",
                authProvider = "GOOGLE",
                enabled = true,
                orgRole = OrgRole.MEMBER,
                joinedAt = null,
                projects = emptyList(),
                canDisable = true,
            )

        val details = aspect.extractDetails(ResponseEntity.ok(member))

        assertThat(details["summary"]).isEqualTo("Member 'dana@acme.example' (member)")
        assertThat(details["context"]).isEqualTo(mapOf("email" to "dana@acme.example", "orgRole" to "MEMBER"))
    }

    private fun message(content: String) =
        ChatMessageResponse(
            id = "m-1",
            role = "USER",
            phase = "General",
            author = "kate@acme.example",
            content = content,
            createdAt = null,
        )
}
