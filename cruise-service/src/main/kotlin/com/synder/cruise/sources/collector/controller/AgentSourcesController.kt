package com.synder.cruise.sources.collector.controller

import com.synder.cruise.sources.collector.service.AgentSnapshotState
import com.synder.cruise.sources.collector.service.AgentSourcesIndex
import com.synder.cruise.sources.collector.service.AgentSourcesService
import com.synder.cruise.sources.collector.service.SnapshotArchiveService
import com.synder.cruise.sources.collector.service.SnapshotRefreshesService
import com.synder.cruise.sources.collector.service.SourceRequestAnswer
import com.synder.cruise.sources.collector.service.SourceRequestBody
import com.synder.cruise.sources.collector.service.SourceRequestsService
import com.synder.cruise.sources.collector.snapshotFile
import jakarta.servlet.http.HttpServletResponse
import java.util.UUID
import org.springframework.core.io.Resource
import org.springframework.http.ContentDisposition
import org.springframework.http.HttpHeaders
import org.springframework.http.ResponseEntity
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

/**
 * A task's sources for the external agent working on it, through the execution it holds ([AgentSourcesService]): the snapshot's
 * index and its files. The agent needs no Jira, Figma or GitHub credentials of its own to read them.
 */
@RestController
@RequestMapping("/api/agent/sources/{executionId}")
@PreAuthorize("hasRole('AGENT')")
class AgentSourcesController(
    private val agentSourcesService: AgentSourcesService,
    private val snapshotArchiveService: SnapshotArchiveService,
    private val sourceRequestsService: SourceRequestsService,
    private val snapshotRefreshesService: SnapshotRefreshesService,
) {
    @GetMapping
    fun index(
        @PathVariable executionId: UUID,
    ): AgentSourcesIndex = agentSourcesService.index(executionId)

    @GetMapping("/files")
    fun file(
        @PathVariable executionId: UUID,
        @RequestParam path: String,
    ): ResponseEntity<Resource> = snapshotFile(agentSourcesService.file(executionId, path))

    /**
     * A repository at the commit the snapshot read it at, as `tar.gz` — written to the answer as git makes it, on this
     * request's own thread, so a large repository is neither held in memory nor cut off by an async timeout.
     */
    @GetMapping("/repos/{repo}/archive")
    fun snapshotArchiveService(
        @PathVariable executionId: UUID,
        @PathVariable repo: String,
        response: HttpServletResponse,
    ) {
        val (_, snapshot) = agentSourcesService.snapshotOf(agentSourcesService.held(executionId))
        val source = snapshotArchiveService.prepare(snapshot, repo)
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

    /** One more source for the snapshot ([SourceRequestsService]): 200 when it is there, 202 when queued, 429 past the run's budget. */
    @PostMapping("/requests")
    fun request(
        @PathVariable executionId: UUID,
        @RequestBody body: SourceRequestBody,
    ): ResponseEntity<SourceRequestAnswer> = sourceRequestsService.ask(executionId, body)

    /** A fresh snapshot of the task ([SnapshotRefreshesService]): 202 queued, 200 one already being collected, 422 collector off, 429 past the cap. */
    @PostMapping("/refresh")
    fun refresh(
        @PathVariable executionId: UUID,
    ): ResponseEntity<AgentSnapshotState> = snapshotRefreshesService.forRun(executionId)

    /** Where snapshot [number] of the task is — what an agent waits on after a refresh; it answers before any has finished. */
    @GetMapping("/snapshots/{number}")
    fun snapshot(
        @PathVariable executionId: UUID,
        @PathVariable number: Int,
    ): AgentSnapshotState = snapshotRefreshesService.stateForRun(executionId, number)

    private companion object {
        const val COMMIT_SHOWN = 12
    }
}
