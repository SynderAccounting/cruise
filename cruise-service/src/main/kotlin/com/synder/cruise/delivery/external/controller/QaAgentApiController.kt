package com.synder.cruise.delivery.external.controller

import com.synder.cruise.audit.Audited
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.PhaseGroup
import com.synder.cruise.delivery.domain.isQaPhase
import com.synder.cruise.delivery.dto.QaAgentApproveRequest
import com.synder.cruise.delivery.dto.QaAgentApproveResponse
import com.synder.cruise.delivery.dto.QaAgentHeartbeatRequest
import com.synder.cruise.delivery.dto.QaAgentLogRequest
import com.synder.cruise.delivery.dto.QaAgentResultRequest
import com.synder.cruise.delivery.dto.QaAgentResultResponse
import com.synder.cruise.delivery.dto.QaAvailableTask
import com.synder.cruise.delivery.dto.QaStartRequest
import com.synder.cruise.delivery.dto.QaStartResponse
import com.synder.cruise.delivery.external.service.AgentApiService
import com.synder.cruise.delivery.service.QaFeature
import com.synder.cruise.sources.collector.service.AgentSnapshotState
import com.synder.cruise.sources.collector.service.AgentSourcesIndex
import com.synder.cruise.sources.collector.service.AgentSourcesService
import com.synder.cruise.sources.collector.service.SnapshotArchiveService
import com.synder.cruise.sources.collector.service.SnapshotRefreshesService
import com.synder.cruise.sources.collector.snapshotFile
import jakarta.servlet.http.HttpServletResponse
import java.util.UUID
import org.springframework.core.io.Resource
import org.springframework.http.ContentDisposition
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.server.ResponseStatusException

/**
 * The QA agent's own surface, split off from [AgentApiController] because it obeys different rules: the
 * other queues hand out a claim and a lease over one execution, while a QA agent polls, works and reports
 * against the task itself — no claim, no token, and three phases to a task rather than one.
 *
 * That last part is why a report names its phase in the path. The agent reads a phase from the queue, works
 * for as long as the work takes, and by the time it reports a person may have approved the phase and moved
 * the task on. Reporting into "whatever phase it is in now" silently files the verdict under the wrong one;
 * naming it makes the mismatch a 409 the agent can read and act on.
 */
@RestController
@RequestMapping("/api/agent/qa")
@PreAuthorize("hasRole('AGENT')")
class QaAgentApiController(
    private val agentApiService: AgentApiService,
    private val agentSourcesService: AgentSourcesService,
    private val snapshotArchiveService: SnapshotArchiveService,
    private val snapshotRefreshesService: SnapshotRefreshesService,
    /** The QA agent family works only for an organization with QA: every endpoint answers 409 otherwise. */
    private val qa: QaFeature,
) {
    companion object {
        private const val COMMIT_SHOWN = 12

        /**
         * The `{phase}` segment as a phase. Accepts what a URL comfortably carries — `test-result` and
         * `TEST_RESULT` are the same phase — and refuses anything outside the QA group, since the other
         * phases have their own endpoints and reporting a QA verdict on IMPLEMENT means the agent is
         * confused about which queue it is serving.
         *
         * Parsed here rather than left to Spring's enum binding, which takes only the exact constant name and
         * any phase at all.
         */
        fun qaPhaseOf(raw: String): DeliveryPhase {
            val name = raw.trim().uppercase().replace('-', '_')
            return DeliveryPhase.entries.find { it.name == name }?.takeIf { it.isQaPhase }
                ?: throw ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "\"$raw\" is not a QA phase — expected one of ${PhaseGroup.QA.phases.joinToString(", ") { it.name }}",
                )
        }

        /**
         * The `phase` a log chunk or a heartbeat names in its body: required, and read as a report's `{phase}` is ([qaPhaseOf]).
         * Both are about the work on one phase, and a phase approved while the agent is still writing must not take what it
         * wrote about the one before.
         */
        fun bodyPhaseOf(raw: String?): DeliveryPhase =
            qaPhaseOf(
                raw?.takeIf { it.isNotBlank() }
                    ?: throw ResponseStatusException(
                        HttpStatus.BAD_REQUEST,
                        "phase is required — the QA phase you are working on: ${PhaseGroup.QA.phases.joinToString(", ") { it.name }}",
                    ),
            )
    }

    /**
     * The QA queue: tasks in a QA phase this agent serves, minus the ones it has already reported on for the
     * phase they are in. No claim follows — a QA report is per phase and a human is in the loop, so the agent
     * polls, works and posts its result straight back.
     */
    @GetMapping("/available")
    fun available(): List<QaAvailableTask> {
        qa.require()
        return agentApiService.availableQa()
    }

    /**
     * The task's sources, as the portal collected them ([AgentSourcesService]): the index of its newest finished snapshot — 404
     * when there is none, and the agent works as before. A QA agent asks for no single source — it holds no run to ask in —
     * but may ask for a fresh snapshot ([refreshSources]).
     */
    @GetMapping("/{taskId}/sources")
    fun sources(
        @PathVariable taskId: UUID,
    ): AgentSourcesIndex {
        qa.require()
        return agentSourcesService.qaIndex(taskId)
    }

    @GetMapping("/{taskId}/sources/files")
    fun sourceFile(
        @PathVariable taskId: UUID,
        @RequestParam path: String,
    ): ResponseEntity<Resource> {
        qa.require()
        return snapshotFile(agentSourcesService.qaFile(taskId, path))
    }

    /** A repository at the commit the snapshot read it at, as `tar.gz`, written to the answer as git makes it. */
    @GetMapping("/{taskId}/sources/repos/{repo}/archive")
    fun sourceArchive(
        @PathVariable taskId: UUID,
        @PathVariable repo: String,
        response: HttpServletResponse,
    ) {
        qa.require()
        val task = agentSourcesService.qaTask(taskId)
        val source = snapshotArchiveService.prepare(agentSourcesService.snapshotOf(task), repo)
        response.contentType = "application/gzip"
        response.setHeader(
            HttpHeaders.CONTENT_DISPOSITION,
            ContentDisposition
                .attachment()
                .filename("${source.repo}-${source.commit.take(COMMIT_SHOWN)}.tar.gz")
                .build()
                .toString(),
        )
        snapshotArchiveService.stream(source, response.outputStream)
    }

    /** A fresh snapshot of the task, for the QA agent working on it ([SnapshotRefreshesService]). */
    @PostMapping("/{taskId}/sources/refresh")
    fun refreshSources(
        @PathVariable taskId: UUID,
    ): ResponseEntity<AgentSnapshotState> {
        qa.require()
        return snapshotRefreshesService.forQa(taskId)
    }

    @GetMapping("/{taskId}/sources/snapshots/{number}")
    fun sourceSnapshot(
        @PathVariable taskId: UUID,
        @PathVariable number: Int,
    ): AgentSnapshotState {
        qa.require()
        return snapshotRefreshesService.stateForQa(taskId, number)
    }

    /** The agent deploying a task to QA itself — Preparation's work, and only there. */
    @PostMapping("/{taskId}/start")
    fun start(
        @PathVariable taskId: UUID,
        @RequestBody(required = false) body: QaStartRequest?,
    ): QaStartResponse {
        qa.require()
        body?.refuseUnknown("The QA start", "testServerNumber")
        return agentApiService.qaStart(taskId, body?.testServerNumber)
    }

    /**
     * Lines of the agent's own log about the phase its body names, for the task's Log tab — each marked as the agent's.
     * Idempotent by `seq`: a chunk the agent already sent on the phase is dropped. Writes nothing else and moves nothing.
     */
    @PostMapping("/{taskId}/log")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun log(
        @PathVariable taskId: UUID,
        @RequestBody body: QaAgentLogRequest,
    ) {
        qa.require()
        agentApiService.qaLog(taskId, bodyPhaseOf(body.phase), body.seq, body.chunk)
    }

    /**
     * The agent is at work on the phase its body names, now, with an optional short note — what the card shows next to the
     * phase. Holds nothing and moves nothing; the portal keeps it in memory only.
     */
    @PostMapping("/{taskId}/heartbeat")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun heartbeat(
        @PathVariable taskId: UUID,
        @RequestBody(required = false) body: QaAgentHeartbeatRequest?,
    ) {
        qa.require()
        agentApiService.qaHeartbeat(taskId, bodyPhaseOf(body?.phase), body?.note)
    }

    /**
     * A QA person's Approve of a QA phase, relayed by the agent: the card's own Approve, credited to the person "via QA
     * agent". Audited as the card's is, under the same action — the agent as the caller, the person in the summary.
     */
    @PostMapping("/{taskId}/phase/{phase}/approve")
    @Audited(action = "approve phase", module = "delivery")
    fun approve(
        @PathVariable taskId: UUID,
        @PathVariable phase: String,
        @RequestBody(required = false) body: QaAgentApproveRequest?,
    ): QaAgentApproveResponse {
        qa.require()
        return agentApiService.qaApprove(taskId, qaPhaseOf(phase), body?.approvedBy)
    }

    /** One report per QA phase, filed against the phase the agent believes it worked on. */
    @PostMapping("/{taskId}/phase/{phase}/result")
    fun result(
        @PathVariable taskId: UUID,
        @PathVariable phase: String,
        @RequestBody body: QaAgentResultRequest,
    ): QaAgentResultResponse {
        qa.require()
        return agentApiService.qaResult(taskId, qaPhaseOf(phase), body)
    }
}
