package com.synder.cruise.delivery.service

import java.util.UUID
import org.mockito.ArgumentMatchers
import org.mockito.Mockito

/**
 * A real [PhaseStarts] that prepares an accepted start on the caller's thread the moment it is handed over: a test sees
 * the start answered, prepared and launched in one call, as it did when starts were not asynchronous. Over a mocked
 * [sessions] every slot asked for is granted ([grantSlots]); a test that wants one refused stubs `reserveSlot` after this.
 */
internal fun startsInPlace(sessions: AgentSessionManager): PhaseStarts {
    grantSlots(sessions)
    return PhaseStarts(sessions) { it.run() }
}

/** Accepted starts that wait for the test to prepare them ([run]) — what a caller sees before the worker gets to it. */
internal class HeldStarts {
    private val held = mutableListOf<Runnable>()

    /** What the runner answers when a worker asks whether the portal is shutting down. */
    var shuttingDown = false

    /** Thrown instead of taking the next start, when set: a pool that will not take work. */
    var refusal: Exception? = null

    val runner =
        object : PhaseStartRunner {
            override fun submit(work: Runnable) {
                refusal?.let { throw it }
                held += work
            }

            override val shuttingDown: Boolean get() = this@HeldStarts.shuttingDown
        }

    val waiting: Int get() = held.size

    /** Prepares every start handed over so far, in order, on the caller's thread. */
    fun run() {
        val now = held.toList()
        held.clear()
        now.forEach { it.run() }
    }
}

/** A real [PhaseStarts] whose accepted starts wait in [held] until the test runs them. */
internal fun heldStarts(
    sessions: AgentSessionManager,
    held: HeldStarts,
): PhaseStarts {
    grantSlots(sessions)
    return PhaseStarts(sessions, held.runner)
}

/** Over a mocked [sessions]: every slot asked for is granted. A real session manager is left alone. */
internal fun grantSlots(sessions: AgentSessionManager) {
    if (!Mockito.mockingDetails(sessions).isMock) return
    Mockito
        .lenient()
        .`when`(sessions.reserveSlot(ArgumentMatchers.any(UUID::class.java) ?: UUID(0, 0)))
        .thenAnswer { SlotReservation(it.arguments[0] as UUID) }
}
