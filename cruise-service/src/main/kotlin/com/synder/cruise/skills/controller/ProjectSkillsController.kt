package com.synder.cruise.skills.controller

import com.synder.cruise.audit.AuditNote
import com.synder.cruise.audit.Audited
import com.synder.cruise.security.Caller
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.shared.dto.CodedErrorResponseDto
import com.synder.cruise.skills.dto.ProjectSkillsRequest
import com.synder.cruise.skills.dto.ProjectSkillsResponse
import com.synder.cruise.skills.service.ProjectSkillsService
import com.synder.cruise.skills.service.SkillPhases
import com.synder.cruise.skills.service.SkillRefusal
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/**
 * Project settings → Phases & skills ([ProjectSkillsService]) for the request's project — the tenant names it, never the
 * client. Everyone who reaches the project reads it — a task's card lists its phases' skills; whoever may change the
 * project's settings — its Leads and Project Managers, and the organization's managers — changes it. A refusal says why,
 * with its code: `{message, code}` ([SkillRefusal]).
 */
@RestController
@RequestMapping("/api/project/skills")
class ProjectSkillsController(
    private val projectSkillsService: ProjectSkillsService,
) {
    @GetMapping
    fun get(): ResponseEntity<ProjectSkillsResponse> = ResponseEntity.ok(projectSkillsService.view(canEdit()))

    /** Replaces the project's mapping: `{phases: {RESEARCH: [{skillId, mode}], …}}`; a phase left out gets no skill. */
    @PutMapping
    @Audited(action = "update-project-skills", module = "settings")
    fun put(
        @RequestBody request: ProjectSkillsRequest,
    ): ResponseEntity<ProjectSkillsResponse> {
        if (!canEdit()) throw SkillRefusal.notProjectEditor()
        val rows = projectSkillsService.replace(request)
        val counts = SkillPhases.SESSION.map { phase -> "${SkillPhases.titleOf(phase)} ${rows.count { it.phase == phase }}" }
        AuditNote.set("Skills per phase: ${counts.joinToString(", ")}")
        return ResponseEntity.ok(projectSkillsService.view(canEdit = true))
    }

    @ExceptionHandler(SkillRefusal::class)
    fun refused(e: SkillRefusal): ResponseEntity<CodedErrorResponseDto> =
        ResponseEntity.status(e.status).body(CodedErrorResponseDto(message = e.message, code = e.code))

    private fun canEdit(): Boolean = Caller.isManager() || Roles.PROJECT_SETTINGS.any(Caller::hasRole)
}
