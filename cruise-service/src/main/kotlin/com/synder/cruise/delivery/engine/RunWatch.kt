package com.synder.cruise.delivery.engine

import com.synder.cruise.delivery.domain.ClaudePauseKind

/** What one run's output says about its sign-in, read line by line as the run goes: Claude's credit running out ([ClaudeCreditWatch]). */
interface RunWatch {
    /** Reads one raw output line: a sentence for the run's log when this line says the run's subscription ran out, else null. */
    fun line(rawLine: String): String?

    /** The run ended; [failed] when it did not succeed. */
    fun ended(failed: Boolean)

    /**
     * Why the run paused its credential, once [line] said so: a subscription's usage limit, or an API key's credit, refusal
     * or rate limit; null while it has paused nothing — what a run that ended on it is told to wait for
     * ([ClaudeCreditPauses.limitReached]).
     */
    val pausedKind: ClaudePauseKind?
        get() = null
}
