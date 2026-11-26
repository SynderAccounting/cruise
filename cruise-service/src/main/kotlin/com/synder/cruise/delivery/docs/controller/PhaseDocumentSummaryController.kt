package com.synder.cruise.delivery.docs.controller

import com.synder.cruise.delivery.docs.PhaseDocumentSummarizer
import com.synder.cruise.delivery.dto.PhaseDocumentSummaryResponse
import java.util.UUID
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

/**
 * A short summary of a phase document, for everyone signed in. Written by Claude on every ask and kept nowhere — nothing
 * changes, so nothing is audited. The call waits for the summary, up to [PhaseDocumentSummarizer.TIMEOUT].
 */
@RestController
@RequestMapping("/api/delivery/{id}/docs")
class PhaseDocumentSummaryController(
    private val summarizer: PhaseDocumentSummarizer,
) {
    @PostMapping("/{phase}/summary")
    fun summarize(
        @PathVariable id: UUID,
        @PathVariable phase: String,
        @RequestParam repo: String,
    ): PhaseDocumentSummaryResponse =
        summarizer.summarize(id, documentPhase(phase), repo).let { PhaseDocumentSummaryResponse(it.summary, it.contentHash) }
}
