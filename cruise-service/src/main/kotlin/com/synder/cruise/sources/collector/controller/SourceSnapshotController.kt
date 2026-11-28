package com.synder.cruise.sources.collector.controller

import com.synder.cruise.audit.Audited
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.delivery.service.TaskActionGuard
import com.synder.cruise.sources.collector.SourceKinds
import com.synder.cruise.sources.collector.domain.SnapshotTrigger
import com.synder.cruise.sources.collector.dto.PhaseReadingChoiceBody
import com.synder.cruise.sources.collector.dto.PhaseReadingView
import com.synder.cruise.sources.collector.dto.SnapshotDetail
import com.synder.cruise.sources.collector.dto.SnapshotSummary
import com.synder.cruise.sources.collector.dto.SourcesResponse
import com.synder.cruise.sources.collector.service.PhaseReadMode
import com.synder.cruise.sources.collector.service.SnapshotReadingService
import com.synder.cruise.sources.collector.service.SnapshotRefreshesService
import com.synder.cruise.sources.collector.service.SourceCollectorService
import com.synder.cruise.sources.collector.service.SourceRequestAnswer
import com.synder.cruise.sources.collector.service.SourceRequestBody
import com.synder.cruise.sources.collector.service.SourceRequestsService
import com.synder.cruise.sources.collector.service.SourceSnapshotReaderService
import com.synder.cruise.sources.collector.snapshotFile
import java.util.UUID
import org.springframework.core.io.Resource
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.server.ResponseStatusException

/**
 * A task's sources for the people looking at its card — like its Documents and its Log, open to every signed-in user to read;
 * a change of them is an action on the task, for whoever may act on it now ([TaskActionGuard]). Agents get theirs through the
 * agent API, by the execution they hold.
 */
@RestController
@RequestMapping("/api/delivery/{id}/sources")
class SourceSnapshotController(
    private val tasks: DeliveryTaskRepository,
    private val sourceSnapshotReaderService: SourceSnapshotReaderService,
    private val sourceCollectorService: SourceCollectorService,
    private val sourceRequestsService: SourceRequestsService,
    private val kinds: SourceKinds,
    private val actionGuard: TaskActionGuard,
    /** Whether the task's phases read its snapshot; null only in tests that build this by hand. */
    private val snapshotReadingService: SnapshotReadingService? = null,
) {
    /** Whether the collector runs, the task's snapshots newest first, the newest one with what it holds, and what may be asked for. */
    @GetMapping
    fun sources(
        @PathVariable id: UUID,
    ): SourcesResponse {
        val task = task(id)
        val all = sourceSnapshotReaderService.snapshots(task.id!!)
        return SourcesResponse(
            sourceSnapshotReaderService.collectorState(),
            all.map { SnapshotSummary.of(it) },
            all.firstOrNull()?.let { sourceSnapshotReaderService.detail(it) },
            runCatching { kinds.available() }.getOrDefault(emptyList()),
            snapshotReadingService?.let { readingOf(it, task) },
        )
    }

    /**
     * Switches the task on or off for `sources.phases` per-task: on, its phases read its snapshot from their next start.
     * Refused (409) in the other modes, where the setting alone decides — a choice would only seem to mean something.
     */
    @PutMapping("/reading")
    @Audited(action = "choose whether a task's phases read its snapshot", module = "delivery")
    fun choose(
        @PathVariable id: UUID,
        @RequestBody body: PhaseReadingChoiceBody,
    ): PhaseReadingView {
        actionGuard.requireMayActOn(id)
        val reading = snapshotReadingService ?: throw ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Snapshot reading is not available")
        val task = task(id)
        val mode = reading.mode()
        if (mode != PhaseReadMode.PER_TASK) {
            throw ResponseStatusException(
                HttpStatus.CONFLICT,
                "Settings → Sources → Phases is \"${mode.setting}\": a task is switched on or off only while it is \"per-task\"",
            )
        }
        reading.choose(task, body.on, SecurityContextHolder.getContext().authentication?.name ?: "someone")
        return readingOf(reading, task)
    }

    private fun readingOf(
        reading: SnapshotReadingService,
        task: DeliveryTask,
    ): PhaseReadingView {
        val mode = reading.mode()
        val chosen = reading.chosen(task)
        val reads =
            when (mode) {
                PhaseReadMode.OFF -> false
                PhaseReadMode.ALL -> true
                PhaseReadMode.PER_TASK -> chosen
            }
        return PhaseReadingView(mode.setting, chosen, reads, reading.waitSeconds())
    }

    @GetMapping("/{number}")
    fun snapshot(
        @PathVariable id: UUID,
        @PathVariable number: Int,
    ): SnapshotDetail {
        val snapshot =
            sourceSnapshotReaderService.snapshot(task(id).id!!, number) ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "No snapshot $number")
        return sourceSnapshotReaderService.detail(snapshot)
    }

    /** A file of snapshot [number] ([snapshotFile]: markdown and pictures to look at, anything else to download). */
    @GetMapping("/{number}/file")
    fun file(
        @PathVariable id: UUID,
        @PathVariable number: Int,
        @RequestParam path: String,
    ): ResponseEntity<Resource> =
        snapshotFile(
            sourceSnapshotReaderService.file(task(id), number, path)
                ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "No file $path in snapshot $number"),
        )

    /** Collects the task's sources again: a new snapshot, the one before it kept as it is. */
    @PostMapping("/refresh")
    @Audited(action = "refresh task sources", module = "delivery")
    fun refresh(
        @PathVariable id: UUID,
    ): ResponseEntity<SnapshotSummary> {
        actionGuard.requireMayActOn(id)
        val task = task(id)
        val busy = sourceSnapshotReaderService.active(task.id!!)
        if (busy != null) throw ResponseStatusException(HttpStatus.CONFLICT, "Snapshot ${busy.number} of ${task.issueKey} is being collected")
        val by = SecurityContextHolder.getContext().authentication?.name ?: "someone"
        val snapshot =
            sourceCollectorService.request(task, SnapshotTrigger.REFRESH, by)
                ?: throw ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, SnapshotRefreshesService.COLLECTOR_OFF)
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(SnapshotSummary.of(snapshot))
    }

    /** Deletes snapshot [number] — its items and its files. One being collected cannot be deleted: 409. */
    @DeleteMapping("/{number}")
    @Audited(action = "delete a task snapshot", module = "delivery")
    fun delete(
        @PathVariable id: UUID,
        @PathVariable number: Int,
    ): ResponseEntity<Void> {
        actionGuard.requireMayActOn(id)
        val task = task(id)
        val snapshot =
            sourceSnapshotReaderService.snapshot(task.id!!, number) ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "No snapshot $number")
        if (snapshot.status.active) {
            throw ResponseStatusException(HttpStatus.CONFLICT, "Snapshot $number of ${task.issueKey} is being collected — wait for it to finish")
        }
        sourceCollectorService.delete(task, snapshot)
        return ResponseEntity.noContent().build()
    }

    /**
     * One more source for the task's newest finished snapshot, asked for by the person calling — as an agent's run asks
     * ([SourceRequestsService]): the same kinds, the same queue and limits, recorded under their name with their reason.
     */
    @PostMapping("/requests")
    @Audited(action = "ask for a task source", module = "delivery")
    fun request(
        @PathVariable id: UUID,
        @RequestBody body: SourceRequestBody,
    ): ResponseEntity<SourceRequestAnswer> {
        actionGuard.requireMayActOn(id)
        val person = SecurityContextHolder.getContext().authentication?.name ?: throw ResponseStatusException(HttpStatus.UNAUTHORIZED)
        return sourceRequestsService.askAsPerson(task(id), person, body)
    }

    private fun task(id: UUID): DeliveryTask = tasks.findById(id).orElseThrow { ResponseStatusException(HttpStatus.NOT_FOUND, "No task $id") }
}
