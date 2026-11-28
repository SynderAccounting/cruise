package com.synder.cruise.delivery.snapshot.controller

import com.synder.cruise.audit.Audited
import com.synder.cruise.delivery.snapshot.service.RunningTaskSettingsService
import com.synder.cruise.delivery.snapshot.service.RunningTasksApplied
import com.synder.cruise.delivery.snapshot.service.RunningTasksApply
import com.synder.cruise.delivery.snapshot.service.RunningTasksReach
import com.synder.cruise.delivery.snapshot.service.RunningTasksScope
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

/**
 * "Also apply to running tasks?" — asked right after a save of a kept key (the Model per phase, a prompt) in the project's or
 * the organization's settings, which reaches only the tasks that start afterwards. Who may ask is the service's rule: whoever
 * may save the key at that level — 403 for anyone else; 400 for a key no task keeps.
 */
@RestController
@RequestMapping("/api/delivery/running-tasks")
class RunningTasksSettingsController(
    private val runningTaskSettingsService: RunningTaskSettingsService,
) {
    /** How many tasks under way keep something else of [key] than their project now, and how many of them have it set for the task. */
    @GetMapping("/reach")
    fun reach(
        @RequestParam key: String,
        @RequestParam scope: RunningTasksScope,
    ): ResponseEntity<RunningTasksReach> = ResponseEntity.ok(runningTaskSettingsService.reach(key, scope))

    /**
     * The project's value or template of the key given to those tasks — but the ones that have it set for the task — from
     * their next session on.
     */
    @PostMapping("/apply")
    @Audited(action = "task settings apply to running tasks", module = "delivery")
    fun apply(
        @RequestBody body: RunningTasksApply,
    ): ResponseEntity<RunningTasksApplied> = ResponseEntity.ok(runningTaskSettingsService.apply(body))
}
