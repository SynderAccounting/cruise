package com.synder.cruise.sources.collector.service

import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.sources.collector.SnapshotCollection
import com.synder.cruise.sources.collector.SnapshotFolder
import com.synder.cruise.sources.collector.SnapshotRecorder
import com.synder.cruise.sources.collector.SourceCollectorRunner
import com.synder.cruise.sources.collector.SourceKinds
import com.synder.cruise.sources.collector.TicketLink
import com.synder.cruise.sources.collector.domain.SourceItem
import com.synder.cruise.sources.collector.domain.SourceItemKind
import com.synder.cruise.sources.collector.domain.SourceItemStatus
import com.synder.cruise.sources.collector.domain.SourceSnapshot
import com.synder.cruise.sources.collector.repository.SourceItemRepository
import com.synder.cruise.sources.render.SnapshotIndexMarkdown
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import mu.KotlinLogging
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.stereotype.Service
import org.springframework.web.server.ResponseStatusException

private val logger = KotlinLogging.logger {}

/**
 * One more source for a task's snapshot, asked for by the agent working on it — the analyst agent's on-demand loads, in
 * Cruise — or by a person on the task's card. Loaded into the newest finished snapshot by the same loaders and on the same
 * threads the collection uses, and recorded with who asked and why; a snapshot otherwise never changes. Each run may ask
 * for `sources.collector.requests.perExecution` sources, and so may each person in each snapshot; one already loaded is
 * answered at once and costs nothing, and one that failed may be asked for again.
 */
@Service
class SourceRequestsService(
    private val agentSourcesService: AgentSourcesService,
    private val items: SourceItemRepository,
    private val folder: SnapshotFolder,
    private val kinds: SourceKinds,
    private val runner: SourceCollectorRunner,
) {
    /**
     * Sources asked for and not yet recorded, by who asked in which snapshot: counted against their budget there the moment
     * they are asked for, and never queued twice into it — a load records its item only when it ends, so the rows alone would
     * let a burst of requests through the budget. Per snapshot, as the budget is: a person works on several tasks, and a run
     * that asked for a refresh asks into the newer snapshot. One portal process, so memory is where this lives.
     */
    private val inFlight = ConcurrentHashMap<String, MutableSet<String>>()

    /** Writes of a snapshot's index by requests, one at a time: two loads ending together must not lose an entry. */
    private val indexWrites = Any()

    /** Who asks, and how much of the snapshot they have asked for — of one kind of item, or of any when it is null. */
    private class Asker(
        /** What their requests in flight into this snapshot are kept under. */
        val key: String,
        /** What an item they asked for says loaded it: the run — `RESEARCH #1` — or the person. */
        val by: String,
        val executionId: UUID?,
        /** How the refusal of one more names them: "this run has", "you have". */
        val subject: String,
        val asked: (SourceItemKind?) -> Long,
    ) {
        /** Whether [item] is one they asked for — what [asked] counted. */
        fun owns(item: SourceItem): Boolean = item.executionId == executionId && (executionId != null || item.loadedBy == by)
    }

    /** One more source asked for by the run [executionId] — held by the agent calling. */
    fun ask(
        executionId: UUID,
        body: SourceRequestBody,
    ): ResponseEntity<SourceRequestAnswer> {
        val execution = agentSourcesService.held(executionId)
        val (task, snapshot) = agentSourcesService.snapshotOf(execution)
        val run = execution.id!!
        val asker =
            Asker("run:${snapshot.id}:$run", "${execution.phaseKey} #${execution.attempt}", run, "this run has") { kind ->
                if (kind == null) {
                    items.countBySnapshotIdAndExecutionId(snapshot.id!!, run)
                } else {
                    items.countBySnapshotIdAndExecutionIdAndKind(snapshot.id!!, run, kind)
                }
            }
        return ask(task.issueKey, snapshot, asker, body)
    }

    /**
     * One more source asked for by [person] on [task]'s card: into its newest finished snapshot, under their name, within
     * the same budget a run has — counted per person in the snapshot.
     */
    fun askAsPerson(
        task: DeliveryTask,
        person: String,
        body: SourceRequestBody,
    ): ResponseEntity<SourceRequestAnswer> {
        val snapshot =
            agentSourcesService.newestFinished(task)
                ?: throw ResponseStatusException(HttpStatus.CONFLICT, "${task.issueKey} has no finished snapshot to add to — Refresh collects one")
        val asker =
            Asker("person:${snapshot.id}:$person", person, null, "you have") { kind ->
                items
                    .findBySnapshotIdOrderByCreatedAt(snapshot.id!!)
                    .count { it.executionId == null && it.loadedBy == person && (kind == null || it.kind == kind) }
                    .toLong()
            }
        return ask(task.issueKey, snapshot, asker, body)
    }

    private fun ask(
        key: String,
        snapshot: SourceSnapshot,
        asker: Asker,
        body: SourceRequestBody,
    ): ResponseEntity<SourceRequestAnswer> {
        val reason =
            body.reason
                ?.trim()
                .orEmpty()
                .take(MAX_REASON)
        if (reason.isEmpty()) throw bad("say why the source matters: reason")
        val link = kinds.requested(body.kind, body.ref?.trim().orEmpty(), key)
        val existing = items.findBySnapshotIdAndSourceId(snapshot.id!!, link.sourceId)
        if (existing?.status == SourceItemStatus.LOADED) {
            return ResponseEntity.ok(SourceRequestAnswer(link.sourceId, LOADED, agentSourcesService.view(existing)))
        }
        val pending = inFlight.computeIfAbsent(asker.key) { ConcurrentHashMap.newKeySet() }
        // A failed attempt of theirs at this very source is replaced, not added to: it counts no more.
        val retried = if (existing != null && asker.owns(existing)) 1 else 0
        synchronized(pending) {
            if (link.sourceId in pending) return ResponseEntity.status(HttpStatus.ACCEPTED).body(SourceRequestAnswer(link.sourceId, QUEUED))
            val budget = agentSourcesService.budget()
            val used = asker.asked(null) - retried + pending.size
            if (used >= budget) {
                throw ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "${asker.subject} asked for $used source(s), the most one may ($budget)")
            }
            kinds.perRun(link)?.let { cap ->
                val prefix = link.sourceId.substringBefore(':') + ":"
                val asked = asker.asked(kinds.itemKind(link)) - retried + pending.count { it.startsWith(prefix) }
                if (asked >= cap) {
                    throw ResponseStatusException(
                        HttpStatus.TOO_MANY_REQUESTS,
                        "${asker.subject} asked for $asked source(s) of this kind, the most one may ($cap)",
                    )
                }
            }
            // Not loaded before — it may load now: the old record of why not goes, the new attempt is recorded instead.
            existing?.let { items.delete(it) }
            pending += link.sourceId
        }
        runner.submit {
            try {
                load(key, snapshot, link, reason, asker.by, asker.executionId)
            } finally {
                inFlight.computeIfPresent(asker.key) { _, sources -> sources.apply { remove(link.sourceId) }.ifEmpty { null } }
            }
        }
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(SourceRequestAnswer(link.sourceId, QUEUED))
    }

    private fun load(
        key: String,
        snapshot: SourceSnapshot,
        link: TicketLink,
        reason: String,
        by: String,
        executionId: UUID?,
    ) {
        try {
            val dir = folder.of(key, snapshot.number)
            kinds.load(link, reason, dir, SnapshotRecorder(snapshot.id!!, items, by, executionId))
            synchronized(indexWrites) {
                folder.writeText(
                    dir,
                    SnapshotCollection.INDEX,
                    SnapshotIndexMarkdown.render(key, snapshot.number, items.findBySnapshotIdOrderByCreatedAt(snapshot.id!!)),
                )
            }
        } catch (_: DataIntegrityViolationException) {
            // The same source, asked for twice at once — or the snapshot deleted meanwhile: nothing more to record.
        } catch (e: Exception) {
            logger.warn { "sources: ${link.sourceId} asked for by $by in snapshot ${snapshot.number} of $key could not be loaded: ${e.message}" }
        }
    }

    private fun bad(message: String) = ResponseStatusException(HttpStatus.BAD_REQUEST, message)

    private companion object {
        const val LOADED = "LOADED"
        const val QUEUED = "QUEUED"
        const val MAX_REASON = 500
    }
}
