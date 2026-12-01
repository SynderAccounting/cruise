package com.synder.cruise.delivery.slack

import java.time.Duration
import java.time.Instant
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** Which delivery of a Slack event is its first: one per event id and organization, remembered for a while, never without bound. */
class SlackEventDeliveriesTest {
    private var now = Instant.parse("2026-12-01T10:00:00Z")
    private val deliveries = SlackEventDeliveries().also { it.clock = { now } }
    private val acme = UUID.randomUUID()
    private val globex = UUID.randomUUID()

    @Test
    fun `an event is delivered first once, to each organization's app`() {
        assertThat(deliveries.firstDelivery(acme, "Ev01")).isTrue()
        assertThat(deliveries.firstDelivery(acme, "Ev01")).isFalse()
        assertThat(deliveries.firstDelivery(globex, "Ev01")).isTrue()
        assertThat(deliveries.firstDelivery(acme, "Ev02")).isTrue()
    }

    /** Slack's last retry of an event comes some minutes after the first delivery: an hour on, its id is let go. */
    @Test
    fun `an event id is kept for an hour`() {
        deliveries.firstDelivery(acme, "Ev01")

        now = now.plus(Duration.ofMinutes(59))
        assertThat(deliveries.firstDelivery(acme, "Ev01")).isFalse()
        now = now.plus(Duration.ofMinutes(2))
        assertThat(deliveries.firstDelivery(acme, "Ev01")).isTrue()
    }

    @Test
    fun `an event forgotten after a failed hand-over is delivered first again`() {
        deliveries.firstDelivery(acme, "Ev01")

        deliveries.forget(acme, "Ev01")

        assertThat(deliveries.firstDelivery(acme, "Ev01")).isTrue()
    }

    /** A burst of events never grows what is kept past its bound: the oldest ids go first. */
    @Test
    fun `at most a bounded number of ids is kept, the oldest going first`() {
        (0..SlackEventDeliveries.MAX_KEPT).forEach { deliveries.firstDelivery(acme, "Ev$it") }

        assertThat(deliveries.firstDelivery(acme, "Ev${SlackEventDeliveries.MAX_KEPT}")).isFalse()
        assertThat(deliveries.firstDelivery(acme, "Ev0")).isTrue()
    }
}
