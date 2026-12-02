package com.synder.cruise.delivery.process

import java.util.concurrent.atomic.AtomicBoolean
import mu.KotlinLogging

private val logger = KotlinLogging.logger {}

/**
 * What a run opened with of its organization's library of skills ([RunSkillsOpener]): the revisions its sandbox shows at
 * their collections' links ([mounts]), held for the run until [close] — called once its process is over, any number of
 * times, and never throwing: it is part of [AgentRun.close]. A run that did not get all of them starts all the same, and
 * says so ([problem]).
 */
class OpenedSkills(
    val mounts: List<ReadOnlyMount>,
    /** Why the run may not find the skills its prompt names, in a sentence its log shows; null when it has them. */
    val problem: String? = null,
    private val release: () -> Unit,
) : AutoCloseable {
    private val closed = AtomicBoolean(false)

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        try {
            release()
        } catch (e: Exception) {
            logger.warn { "A run's skills were not all let go of: ${e.message}" }
        }
    }

    companion object {
        /** Nothing of a library: the root project's run, a run with no project open, a check's. */
        val NONE = OpenedSkills(emptyList()) {}

        /** Nothing of a library because it could not be read or held: the run starts without it, and [problem] says so. */
        fun without(problem: String) = OpenedSkills(emptyList(), problem) {}
    }
}
