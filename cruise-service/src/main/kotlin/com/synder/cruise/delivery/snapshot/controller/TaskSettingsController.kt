package com.synder.cruise.delivery.snapshot.controller

import com.synder.cruise.audit.Audited
import com.synder.cruise.delivery.service.TaskActionGuard
import com.synder.cruise.delivery.snapshot.dto.TaskSessionResponse
import com.synder.cruise.delivery.snapshot.dto.TaskSettingsEdit
import com.synder.cruise.delivery.snapshot.dto.TaskSettingsResponse
import com.synder.cruise.delivery.snapshot.service.TaskSettingsViewService
import java.util.UUID
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

@RestController
@RequestMapping("/api/delivery/{taskId}")
class TaskSettingsController(
    private val taskSettingsViewService: TaskSettingsViewService,
    /** Somebody with no project role changes nothing, even of a task they own; the rest is the service's rule. */
    private val actionGuard: TaskActionGuard,
) {
    @GetMapping("/settings")
    fun settings(
        @PathVariable taskId: UUID,
    ): ResponseEntity<TaskSettingsResponse> = ResponseEntity.ok(taskSettingsViewService.settings(taskId))

    @GetMapping("/sessions")
    fun sessions(
        @PathVariable taskId: UUID,
    ): ResponseEntity<List<TaskSessionResponse>> = ResponseEntity.ok(taskSettingsViewService.sessions(taskId))

    /**
     * "Use {Project}'s settings": the project's current settings taken into the task as its next version, from its next
     * session on; answers as `GET /settings` does. Who may press it is the service's rule (it needs the task): the task's
     * owner, a manager or the project's manager — 403 for anyone else; 409 before the task's first start.
     */
    @PostMapping("/settings/use-project")
    @Audited(action = "task settings use project", module = "delivery")
    fun useProject(
        @PathVariable taskId: UUID,
    ): ResponseEntity<TaskSettingsResponse> {
        actionGuard.requireMayActInProject()
        return ResponseEntity.ok(taskSettingsViewService.useProject(taskId))
    }

    /**
     * What the task keeps, changed for it alone — its own engine and model of each phase, items taken from the project one by
     * one — as its next version, from its next session on; answers as `GET /settings` does. The task's owner, a manager or
     * the project's manager — 403 for anyone else; 400 for a change that cannot be made; 409 before the task's first start,
     * and when the version the change was made over is no longer the current one.
     */
    @PutMapping("/settings")
    @Audited(action = "task settings edit", module = "delivery")
    fun edit(
        @PathVariable taskId: UUID,
        @RequestBody body: TaskSettingsEdit,
    ): ResponseEntity<TaskSettingsResponse> {
        actionGuard.requireMayActInProject()
        return ResponseEntity.ok(taskSettingsViewService.edit(taskId, body))
    }
}
