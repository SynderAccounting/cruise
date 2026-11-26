package com.synder.cruise.delivery.domain

import java.time.Instant
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class QaClarificationCommentsTest {
    @Test
    fun `comments survive a round trip through the column`() {
        val comments =
            listOf(
                QaClarificationComment("Jane Doe", Instant.parse("2026-10-02T10:03:41Z"), "Use tenant acme-sandbox."),
                QaClarificationComment(null, null, "and the EU region"),
            )

        val decoded = QaClarificationComments.decode(QaClarificationComments.encode(comments))

        assertThat(decoded).isEqualTo(comments)
    }

    @Test
    fun `a blank or broken column reads as no comments`() {
        assertThat(QaClarificationComments.decode(null)).isEmpty()
        assertThat(QaClarificationComments.decode("  ")).isEmpty()
        assertThat(QaClarificationComments.decode("not json")).isEmpty()
    }
}
