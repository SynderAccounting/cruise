package com.synder.cruise.delivery.slack

import java.time.Duration
import java.time.Instant
import java.util.UUID
import org.springframework.stereotype.Component

/**
 * The Slack events delivered lately, by organization and Slack's `event_id`, to tell an event's first delivery from the ones
 * after it. Slack sends an event again — up to three times over some minutes, `X-Slack-Retry-Num` saying which — whenever
 * it heard no answer within three seconds, whether or not the delivery before was handled.
 *
 * In memory, as one portal process serves the events: a restart forgets them, and at worst an event is handled twice. An id
 * is kept for [KEPT_FOR], well past Slack's last retry, and no more than [MAX_KEPT] are kept, the oldest going first.
 */
@Component
class SlackEventDeliveries {
    /** When each id was first delivered, oldest first. Guarded by itself. */
    private val delivered =
        object : LinkedHashMap<String, Instant>() {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Instant>?): Boolean = size > MAX_KEPT
        }

    /** What time it is; a test moves it. */
    internal var clock: () -> Instant = { Instant.now() }

    /** Whether this is the first delivery of event [eventId] to organization [orgId]'s app; noted as delivered either way. */
    fun firstDelivery(
        orgId: UUID,
        eventId: String,
    ): Boolean {
        val now = clock()
        synchronized(delivered) {
            forgetDeliveredBefore(now.minus(KEPT_FOR))
            return delivered.putIfAbsent(keyOf(orgId, eventId), now) == null
        }
    }

    /** Forgets event [eventId] of organization [orgId], so its next delivery counts as its first: this one was not handled. */
    fun forget(
        orgId: UUID,
        eventId: String,
    ) {
        synchronized(delivered) { delivered.remove(keyOf(orgId, eventId)) }
    }

    /** Drops the ids first delivered before [cutoff]: the map is in delivery order, so they are its head. */
    private fun forgetDeliveredBefore(cutoff: Instant) {
        val oldest = delivered.values.iterator()
        while (oldest.hasNext() && oldest.next().isBefore(cutoff)) oldest.remove()
    }

    private fun keyOf(
        orgId: UUID,
        eventId: String,
    ): String = "$orgId/$eventId"

    internal companion object {
        /** How long an event's id is kept: Slack's last retry comes about five minutes after the first delivery. */
        val KEPT_FOR: Duration = Duration.ofHours(1)

        /** The most ids kept, so a burst of events cannot grow it without bound. */
        const val MAX_KEPT = 10_000
    }
}
