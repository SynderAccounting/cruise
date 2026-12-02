package com.synder.cruise.delivery.external.controller

import com.synder.cruise.delivery.dto.AgentExecutionStatus
import com.synder.cruise.delivery.dto.AgentExecutionSummary
import com.synder.cruise.delivery.dto.AgentHeartbeatRequest
import com.synder.cruise.delivery.dto.AgentLogRequest
import com.synder.cruise.delivery.dto.AgentResultResponse
import com.synder.cruise.delivery.dto.AgentSkillsReport
import com.synder.cruise.delivery.dto.AnalystClaimResponse
import com.synder.cruise.delivery.dto.AnalystResultRequest
import com.synder.cruise.delivery.external.service.AgentApiService
import java.util.UUID
import org.springframework.core.io.InputStreamResource
import org.springframework.core.io.Resource
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/**
 * The analyst agent's surface — RESEARCH, DESIGN and PLAN, the phases whose entire output is a document.
 *
 * Its own controller rather than more endpoints on [AgentApiController], because what an agent is handed
 * and what it hands back are different work: no pull request, no branch to push, no repository write at
 * all. It reads the repositories with its own credentials and returns markdown; the portal writes and
 * commits that document where a local session would have left it. Everything in between — the claim, the
 * lease, the heartbeat, the log — is the same protocol, so those calls are the same service's.
 *
 * One base path per agent family is deliberate: an analyst agent is configured with
 * `/api/agent/analyst` and never has to know that some of its calls are implemented next door.
 */
@RestController
@RequestMapping("/api/agent/analyst")
@PreAuthorize("hasRole('AGENT')")
class AnalystAgentApiController(
    private val agentApiService: AgentApiService,
) {
    /** Runs waiting for an analyst agent, narrowed to the analysis phases this one declared. */
    @GetMapping("/available")
    fun available(): List<AgentExecutionSummary> = agentApiService.availableAnalyst()

    /**
     * Takes one run: the lease starts here, and the response is the whole work order. The optional body says what skills the
     * agent has and the engine it runs on.
     */
    @PostMapping("/executions/{id}/claim")
    fun claim(
        @PathVariable id: UUID,
        @RequestBody(required = false) body: AgentSkillsReport?,
    ): AnalystClaimResponse = agentApiService.claimAnalyst(id, body)

    @PostMapping("/executions/{id}/heartbeat")
    fun heartbeat(
        @PathVariable id: UUID,
        @RequestBody body: AgentHeartbeatRequest,
    ) = agentApiService.heartbeat(id, body.claimToken, body.report())

    @PostMapping("/executions/{id}/log")
    fun log(
        @PathVariable id: UUID,
        @RequestBody body: AgentLogRequest,
    ) = agentApiService.appendLog(id, body.claimToken, body.chunk)

    /** The document, or the reason there is none. Terminal: the phase ends on this call. */
    @PostMapping("/executions/{id}/result")
    fun result(
        @PathVariable id: UUID,
        @RequestBody body: AnalystResultRequest,
    ): AgentResultResponse = agentApiService.analystResult(id, body)

    @GetMapping("/executions/{id}")
    fun status(
        @PathVariable id: UUID,
    ): AgentExecutionStatus = agentApiService.status(id)

    /** A Jira attachment's bytes — the agent has no Jira credentials, so the portal fetches them. */
    @GetMapping("/executions/{id}/attachments/{index}")
    fun attachment(
        @PathVariable id: UUID,
        @PathVariable index: Int,
    ): ResponseEntity<Resource> {
        val file = agentApiService.attachment(id, index)
        return ResponseEntity
            .ok()
            .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"${file.name}\"")
            .contentType(MediaType.APPLICATION_OCTET_STREAM)
            .body(InputStreamResource(file.stream))
    }
}
