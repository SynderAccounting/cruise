package com.synder.cruise.delivery.external

import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.isQaPhase
import com.synder.cruise.delivery.dto.QaAgentWorkingInfo
import com.synder.cruise.delivery.external.service.AgentApiService
import com.synder.cruise.delivery.external.service.QaAgentService
import java.time.Instant
import java.util.Collections
import java.util.UUID
import org.springframework.stereotype.Component

/**
 * What QA agents say about the work they are doing ([AgentApiService.qaHeartbeat], [AgentApiService.qaLog]), per task and
 * only for the QA phase it was last heard about: the latest heartbeat, which its card shows; which of each agent's log
 * chunks were written already, so a retried one is not written twice; and how much of the phase's log budget is used.
 *
 * Kept in memory and nowhere else: none of it decides anything — a QA agent holds no claim and no lease ([QaAgentService])
 * — and a restart losing it costs little. The card then shows nothing until the agent's next heartbeat, a chunk retried
 * across the restart may be written twice, and the phase's budget starts again. Not a column of `delivery_tasks` and not a
 * table of its own: it says who is at work right now, and that is no part of what the task is.
 *
 * A task is forgotten once its phase is over: when a call is about another phase than the one kept, when its card shows
 * it has moved on or left QA, and after the agent's report on it or a relayed approval ([forget]). At most [TASKS_KEPT]
 * tasks are kept, the one touched longest ago going first.
 */
@Component
class QaAgentActivity {
    /** Each task's state, in the order they were last touched. Every access holds its monitor. */
    private val tasks =
        object : LinkedHashMap<UUID, TaskActivity>(INITIAL_CAPACITY, LOAD_FACTOR, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<UUID, TaskActivity>?): Boolean = size > TASKS_KEPT
        }

    private data class Heartbeat(
        val agent: String,
        val at: Instant,
        val note: String?,
    )

    /** What is known about one task's QA [phase]: who was heard last, which chunks each agent sent, and how much was written. */
    private class TaskActivity(
        val phase: DeliveryPhase,
    ) {
        var heartbeat: Heartbeat? = null
        val seqs = HashMap<String, MutableSet<Long>>()
        var bytesWritten = 0L
    }

    /** What [admitChunk] decided about a chunk. */
    enum class Admission {
        /** Write it: its seq is taken and its bytes counted. */
        WRITE,

        /** A retry of a chunk already written: write nothing. */
        ALREADY_WRITTEN,

        /** The phase's log budget cannot take it: write nothing, its seq stays free. */
        OVER_BUDGET,
    }

    /** [taskId]'s state for [phase]; a fresh one when what is kept is about another phase. Called holding the monitor. */
    private fun stateOf(
        taskId: UUID,
        phase: DeliveryPhase,
    ): TaskActivity = tasks[taskId]?.takeIf { it.phase == phase } ?: TaskActivity(phase).also { tasks[taskId] = it }

    /** [agent] is working on [phase] of task [taskId] now; [note] is what it says it is doing. Replaces the task's previous heartbeat. */
    fun heard(
        taskId: UUID,
        phase: DeliveryPhase,
        agent: String,
        note: String?,
    ) = synchronized(tasks) {
        stateOf(taskId, phase).heartbeat = Heartbeat(agent, Instant.now(), noteOf(note))
    }

    /**
     * Who [task]'s card shows at work: the agent heard from last on the phase the task is in. Nobody once the task has moved
     * on from that phase, left QA or was handed over to people — and then the task is forgotten — and nobody when the agent
     * reported on the phase after it was last heard: the report ends its work there.
     */
    fun workingOn(task: DeliveryTask): QaAgentWorkingInfo? {
        val id = task.id ?: return null
        synchronized(tasks) {
            val kept = tasks[id] ?: return null
            if (isOver(task, kept.phase)) {
                tasks.remove(id)
                return null
            }
            // The kept phase may be ahead of [task] — a copy loaded just before the move — and is then kept, not shown.
            val beat = kept.heartbeat?.takeIf { kept.phase == task.phase } ?: return null
            val reportedAt = task.qaAgentResolutionAt?.takeIf { task.qaAgentResolutionPhase == task.phase }
            if (reportedAt != null && !beat.at.isAfter(reportedAt)) return null
            return QaAgentWorkingInfo(agent = beat.agent, phase = kept.phase, lastHeardAt = beat.at, note = beat.note)
        }
    }

    /**
     * Admits chunk [seq] of [agent]'s log on [phase] of task [taskId], [bytes] long as written: [Admission.WRITE] takes its
     * seq and counts its bytes against the phase's budget — [PHASE_BUDGET_BYTES] for all its agents together — and
     * [Admission.ALREADY_WRITTEN] or [Admission.OVER_BUDGET] change nothing. The last [SEQS_KEPT] seqs of each agent's log on
     * a phase are kept.
     */
    fun admitChunk(
        taskId: UUID,
        phase: DeliveryPhase,
        agent: String,
        seq: Long,
        bytes: Int,
    ): Admission =
        synchronized(tasks) {
            val state = stateOf(taskId, phase)
            val seqs = state.seqs.getOrPut(agent) { recentSeqs() }
            when {
                seq in seqs -> Admission.ALREADY_WRITTEN
                state.bytesWritten + bytes > PHASE_BUDGET_BYTES -> Admission.OVER_BUDGET
                else -> {
                    seqs.add(seq)
                    state.bytesWritten += bytes
                    Admission.WRITE
                }
            }
        }

    /** Gives back what [admitChunk] took for a chunk that was not written after all: the agent's retry has to be. */
    fun releaseChunk(
        taskId: UUID,
        phase: DeliveryPhase,
        agent: String,
        seq: Long,
        bytes: Int,
    ) = synchronized(tasks) {
        val state = tasks[taskId]?.takeIf { it.phase == phase } ?: return@synchronized
        state.seqs[agent]?.remove(seq)
        state.bytesWritten = (state.bytesWritten - bytes).coerceAtLeast(0)
    }

    /** Forgets task [taskId]: its phase is over for the agents — reported on, approved, or handed over to people. */
    fun forget(taskId: UUID) =
        synchronized(tasks) {
            tasks.remove(taskId)
            Unit
        }

    /** How many tasks are kept now. */
    internal fun size(): Int = synchronized(tasks) { tasks.size }

    companion object {
        /** The longest note the card shows; a longer one is cut. */
        const val NOTE_MAX = 200

        /**
         * The most one chunk of a QA agent's log may weigh as written — every line marked ([marked]) — in bytes of UTF-8:
         * 64 KB. Measured on what lands in the task's row, so many short lines cannot grow past it by their marks.
         */
        const val CHUNK_MAX_BYTES = 64 * 1024

        /** The most a task's QA phase takes of its agents' logs, as written, in bytes of UTF-8: 2 MB. */
        const val PHASE_BUDGET_BYTES = 2 * 1024 * 1024

        /** How many seqs of one agent's log on one phase are remembered: a retry comes seconds after the first try, not a thousand chunks later. */
        const val SEQS_KEPT = 1000

        /** How many tasks are kept at most; the one touched longest ago goes first. */
        const val TASKS_KEPT = 500

        private const val INITIAL_CAPACITY = 64
        private const val LOAD_FACTOR = 0.75f

        private val WHITESPACE = Regex("\\s+")

        /** The mark every line of a QA agent's log carries in the task's log, so it reads as the agent's and not the portal's. */
        fun linePrefix(agent: String): String = "[QA agent $agent] "

        /**
         * [chunk] as the task's log shows it: each of its lines marked as [agent]'s ([linePrefix]), and ended with a line
         * break, so the next line written — the portal's own or another chunk — starts a line of its own. Empty for an
         * empty chunk.
         */
        fun marked(
            agent: String,
            chunk: String,
        ): String {
            if (chunk.isEmpty()) return ""
            val prefix = linePrefix(agent)
            return chunk
                .replace("\r\n", "\n")
                .removeSuffix("\n")
                .split('\n')
                .joinToString(separator = "") { "$prefix$it\n" }
        }

        /**
         * How many bytes of UTF-8 [marked] makes of [chunk] — counted in one pass, not built, so a chunk far past the cap
         * costs no copy of itself to refuse. [marked] keeps each line, drops the `\r` of a `\r\n` and one trailing line
         * break, and gives every line the prefix and a `\n`: L lines of a text of B bytes come to L × (prefix + 1) + B − (L − 1).
         */
        fun markedLength(
            agent: String,
            chunk: String,
        ): Long {
            if (chunk.isEmpty()) return 0
            var bytes = 0L
            var newlines = 0L
            var crlf = 0L
            var i = 0
            while (i < chunk.length) {
                val c = chunk[i]
                if (c == '\n') {
                    newlines++
                    if (i > 0 && chunk[i - 1] == '\r') crlf++
                }
                val pair = Character.isHighSurrogate(c) && i + 1 < chunk.length && Character.isLowSurrogate(chunk[i + 1])
                bytes += utf8Bytes(c, pair)
                i += if (pair) 2 else 1
            }
            val trailing = if (chunk.endsWith('\n')) 1L else 0L
            val text = bytes - crlf - trailing
            val lines = newlines - trailing + 1
            val prefix = linePrefix(agent).toByteArray(Charsets.UTF_8).size
            return lines * (prefix + 1) + text - (lines - 1)
        }

        /** The bytes of UTF-8 one char takes — a surrogate [pair] four for both; a lone surrogate counted high, as three. */
        private fun utf8Bytes(
            c: Char,
            pair: Boolean,
        ): Long =
            when {
                pair -> 4
                c.code < 0x80 -> 1
                c.code < 0x800 -> 2
                else -> 3
            }

        /** A note as the card shows it: one line, trimmed, at most [NOTE_MAX] characters; null when there is nothing in it. */
        fun noteOf(note: String?): String? {
            val line = note?.replace(WHITESPACE, " ")?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            return if (line.length <= NOTE_MAX) line else line.take(NOTE_MAX - 1).trimEnd() + "…"
        }

        /** Whether what is kept about [phase] is over for [task]: it left QA, was handed over, or moved past that phase. */
        private fun isOver(
            task: DeliveryTask,
            phase: DeliveryPhase,
        ): Boolean = !task.phase.isQaPhase || task.qaHandedOverAt != null || task.phase.ordinal > phase.ordinal

        /** A set that keeps the [SEQS_KEPT] seqs added last. */
        private fun recentSeqs(): MutableSet<Long> =
            Collections.newSetFromMap(
                object : LinkedHashMap<Long, Boolean>() {
                    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, Boolean>?): Boolean = size > SEQS_KEPT
                },
            )
    }
}
