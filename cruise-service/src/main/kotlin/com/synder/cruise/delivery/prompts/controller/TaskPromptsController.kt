package com.synder.cruise.delivery.prompts.controller

import com.synder.cruise.delivery.prompts.dto.SessionPromptDetail
import com.synder.cruise.delivery.prompts.service.TaskPromptsService
import java.util.UUID
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

@RestController
@RequestMapping("/api/delivery/{taskId}/prompts")
class TaskPromptsController(
    private val taskPromptsService: TaskPromptsService,
) {
    @GetMapping("/{executionId}")
    fun get(
        @PathVariable taskId: UUID,
        @PathVariable executionId: UUID,
    ): ResponseEntity<SessionPromptDetail> = ResponseEntity.ok(taskPromptsService.get(taskId, executionId))
}
