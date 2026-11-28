package com.synder.cruise.delivery.prompts.controller

import com.synder.cruise.audit.Audited
import com.synder.cruise.delivery.prompts.PromptKey
import com.synder.cruise.delivery.prompts.PromptTemplateInvalid
import com.synder.cruise.delivery.prompts.dto.PromptInvalidResponse
import com.synder.cruise.delivery.prompts.dto.TaskPromptTemplateEdit
import com.synder.cruise.delivery.prompts.dto.TaskPromptTemplateView
import com.synder.cruise.delivery.prompts.service.TaskPromptTemplatesService
import com.synder.cruise.delivery.service.TaskActionGuard
import com.synder.cruise.delivery.snapshot.dto.TaskSettingsResponse
import java.util.UUID
import mu.KotlinLogging
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

private val logger = KotlinLogging.logger {}

/**
 * A task's own prompt texts ([TaskPromptTemplatesService]) — the project's prompt editors' alone (403 for anybody else, the
 * task's owner included). A write answers as `GET /api/delivery/{taskId}/settings` does; a text that cannot be saved is a 400
 * `PROMPT_INVALID` listing every reason, as on the Prompts pages; a write before the task's first start, or over a settings
 * version that is no longer its current one, a 409.
 *
 * - `GET` — every prompt key: what the task keeps and its project's now, each with its text.
 * - `PUT /{key}` `{ body, baseVersion }` — the task's own text of the key.
 * - `DELETE /{key}?baseVersion=` — the project's template of the key again.
 */
@RestController
@RequestMapping("/api/delivery/{taskId}/prompt-templates")
class TaskPromptTemplateController(
    private val taskPromptTemplatesService: TaskPromptTemplatesService,
    private val actionGuard: TaskActionGuard,
) {
    @GetMapping
    fun list(
        @PathVariable taskId: UUID,
    ): ResponseEntity<List<TaskPromptTemplateView>> = ResponseEntity.ok(taskPromptTemplatesService.list(taskId))

    @PutMapping("/{key}")
    @Audited(action = "task prompt edit", module = "delivery")
    fun save(
        @PathVariable taskId: UUID,
        @PathVariable key: PromptKey,
        @RequestBody body: TaskPromptTemplateEdit,
    ): ResponseEntity<TaskSettingsResponse> {
        actionGuard.requireMayActInProject()
        return ResponseEntity.ok(taskPromptTemplatesService.save(taskId, key, body))
    }

    @DeleteMapping("/{key}")
    @Audited(action = "task prompt reset", module = "delivery")
    fun reset(
        @PathVariable taskId: UUID,
        @PathVariable key: PromptKey,
        @RequestParam(required = false) baseVersion: Int?,
    ): ResponseEntity<TaskSettingsResponse> {
        actionGuard.requireMayActInProject()
        return ResponseEntity.ok(taskPromptTemplatesService.reset(taskId, key, baseVersion))
    }

    @ExceptionHandler(PromptTemplateInvalid::class)
    fun invalid(e: PromptTemplateInvalid): ResponseEntity<PromptInvalidResponse> {
        logger.info { "task prompts: refused — ${e.problems.joinToString(" ")}" }
        return ResponseEntity
            .status(HttpStatus.BAD_REQUEST)
            .body(PromptInvalidResponse(PromptTemplateInvalid.CODE, "The prompt cannot be saved", e.problems))
    }
}
