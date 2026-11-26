package com.synder.cruise.delivery.docs.controller

import com.synder.cruise.delivery.docs.DocumentSummary
import com.synder.cruise.delivery.docs.PhaseDocumentSummarizer
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.Mockito

class PhaseDocumentSummaryControllerTest {
    private val id = UUID.randomUUID()
    private val asked = mutableListOf<String>()

    private val summarizer: PhaseDocumentSummarizer =
        Mockito.mock(PhaseDocumentSummarizer::class.java) { call ->
            if (call.method.name == "summarize") {
                asked += "${call.arguments[0]}|${call.arguments[1]}|${call.arguments[2]}"
                DocumentSummary("- One.\n- Two.", "abc")
            } else {
                null
            }
        }

    @Test
    fun `a summary is asked for the phase named in any case, and is the answer with the hash of what it was written from`() {
        val answer = PhaseDocumentSummaryController(summarizer).summarize(id, "research", "core")

        assertThat(asked).containsExactly("$id|RESEARCH|core")
        assertThat(answer.summary).isEqualTo("- One.\n- Two.")
        assertThat(answer.contentHash).isEqualTo("abc")
    }

    @Test
    fun `a phase there is none of is a bad request, echoing a hundred characters of it at most`() {
        assertThatThrownBy { PhaseDocumentSummaryController(summarizer).summarize(id, "lunch", "core") }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessage("There is no phase lunch")
        assertThatThrownBy { PhaseDocumentSummaryController(summarizer).summarize(id, "x".repeat(5000), "core") }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessage("There is no phase ${"x".repeat(100)}")
        assertThat(asked).isEmpty()
    }
}
