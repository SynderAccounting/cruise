package com.synder.cruise.delivery.docs.controller

import com.synder.cruise.audit.Audited
import com.synder.cruise.delivery.docs.PhaseDocumentEditor
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.dto.PhaseDocumentEditRequest
import com.synder.cruise.delivery.dto.PhaseDocumentEditResponse
import com.synder.cruise.delivery.service.TaskActionGuard
import java.util.UUID
import org.springframework.http.HttpStatus
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.server.ResponseStatusException

/**
 * A person's edit of the document of the phase a task waits to have approved — for whoever may act on the task now, like the
 * card's other actions ([TaskActionGuard]), and audited. Apart from [DeliveryController] so the edit's collaborators stay out
 * of it. The answer says where the text went; the tab reads the document again itself.
 */
@RestController
@RequestMapping("/api/delivery/{id}/docs")
class PhaseDocumentEditController(
    private val editor: PhaseDocumentEditor,
    private val actionGuard: TaskActionGuard,
) {
    @PutMapping("/{phase}")
    @Audited(action = "edit a phase document", module = "delivery")
    fun edit(
        @PathVariable id: UUID,
        @PathVariable phase: String,
        @RequestParam repo: String,
        @RequestBody body: PhaseDocumentEditRequest,
    ): PhaseDocumentEditResponse {
        actionGuard.requireMayActOn(id)
        val documentPhase = documentPhase(phase)
        val by = SecurityContextHolder.getContext().authentication?.name ?: throw ResponseStatusException(HttpStatus.UNAUTHORIZED)
        val outcome = editor.edit(id, documentPhase, repo, body.content, body.base, by)
        return PhaseDocumentEditResponse(outcome.writtenTo, outcome.warnings)
    }
}

/** The phase a docs path names, in any case — a bad request when there is none, echoing a hundred characters of it at most. */
internal fun documentPhase(phase: String): DeliveryPhase =
    DeliveryPhase.entries.find { it.name.equals(phase, ignoreCase = true) }
        ?: throw IllegalArgumentException("There is no phase ${phase.take(100)}")
