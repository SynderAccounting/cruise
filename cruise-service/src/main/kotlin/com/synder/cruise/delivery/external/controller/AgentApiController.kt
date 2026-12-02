package com.synder.cruise.delivery.external.controller

import com.synder.cruise.delivery.dto.AgentClaimResponse
import com.synder.cruise.delivery.dto.AgentExecutionStatus
import com.synder.cruise.delivery.dto.AgentExecutionSummary
import com.synder.cruise.delivery.dto.AgentHeartbeatRequest
import com.synder.cruise.delivery.dto.AgentLogRequest
import com.synder.cruise.delivery.dto.AgentResultRequest
import com.synder.cruise.delivery.dto.AgentResultResponse
import com.synder.cruise.delivery.dto.AgentSkillsReport
import com.synder.cruise.delivery.external.AgentBriefs
import com.synder.cruise.delivery.external.service.AgentApiService
import java.util.UUID
import org.springframework.core.io.InputStreamResource
import org.springframework.core.io.Resource
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.server.ResponseStatusException

@RestController
@RequestMapping("/api/agent")
@PreAuthorize("hasRole('AGENT')")
class AgentApiController(
    private val agentApiService: AgentApiService,
    private val agentBriefs: AgentBriefs,
) {
    /**
     * This agent's brief — every family of phases it serves, with this portal's address in it — as markdown. An agent reads
     * it at start and before it polls; sent back as If-None-Match, the ETag makes an unchanged brief a 304.
     */
    @GetMapping("/brief")
    fun brief(): ResponseEntity<String> {
        val text = agentBriefs.forPhases(agentApiService.servedPhases(), portalUrl())
        if (text.isEmpty()) throw ResponseStatusException(HttpStatus.NOT_FOUND, "no brief covers the phases this agent serves")
        return briefResponse(text)
    }

    @GetMapping("/implement/available")
    fun implementAvailable(): List<AgentExecutionSummary> = agentApiService.availableImplement()

    @GetMapping("/review/available")
    fun reviewAvailable(): List<AgentExecutionSummary> = agentApiService.availableReview()

    @GetMapping("/handover/available")
    fun handoverAvailable(): List<AgentExecutionSummary> = agentApiService.availableHandover()

    /** Takes the run; the optional body says what skills the agent has and the engine it runs on. */
    @PostMapping("/executions/{id}/claim")
    fun claim(
        @PathVariable id: UUID,
        @RequestBody(required = false) body: AgentSkillsReport?,
    ): AgentClaimResponse = agentApiService.claim(id, body)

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

    /** The run's outcome and its document; answered with what was filed. Terminal: the run ends on this call. */
    @PostMapping("/executions/{id}/result")
    fun result(
        @PathVariable id: UUID,
        @RequestBody body: AgentResultRequest,
    ): AgentResultResponse = agentApiService.result(id, body)

    @GetMapping("/executions/{id}")
    fun status(
        @PathVariable id: UUID,
    ): AgentExecutionStatus = agentApiService.status(id)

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
