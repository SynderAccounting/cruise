package com.synder.cruise.delivery.dto

import com.synder.cruise.delivery.domain.DeliveryPhase
import java.time.Instant
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** A QA agent at work shows as silent once it has not been heard from for the project's threshold, and not before. */
class QaAgentWorkingInfoTest {
    private val heard = Instant.parse("2026-12-07T14:05:00Z")
    private val working = QaAgentWorkingInfo(agent = "helm", phase = DeliveryPhase.TESTING, lastHeardAt = heard, note = "check 4 of 7")

    @Test
    fun `silent from the threshold on, with the minutes and the threshold the card names`() {
        val before = working.silentAfter(30, heard.plusSeconds(29 * 60 + 59))
        assertThat(before.silentMinutes).isNull()
        assertThat(before.silenceThresholdMinutes).isEqualTo(30)

        val after = working.silentAfter(30, heard.plusSeconds(42 * 60))
        assertThat(after.silentMinutes).isEqualTo(42)
        assertThat(after.note).isEqualTo("check 4 of 7")
    }
}
