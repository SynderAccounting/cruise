package com.synder.cruise.skills.controller

import com.synder.cruise.audit.AuditNote
import com.synder.cruise.audit.Audited
import com.synder.cruise.shared.dto.CodedErrorResponseDto
import com.synder.cruise.skills.dto.CollectionProjectsRequest
import com.synder.cruise.skills.dto.MarkSkillRequest
import com.synder.cruise.skills.dto.SkillCollectionResponse
import com.synder.cruise.skills.dto.SkillLibraryResponse
import com.synder.cruise.skills.service.CollectionProjectsService
import com.synder.cruise.skills.service.SkillLibraryService
import com.synder.cruise.skills.service.SkillMarkService
import com.synder.cruise.skills.service.SkillPhases
import com.synder.cruise.skills.service.SkillRefusal
import com.synder.cruise.skills.service.SkillRemovalService
import java.util.UUID
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/**
 * The organization's Skills page over the request's organization — the tenant names it, never the client: its library
 * ([SkillLibraryService]), the projects each collection is for ([CollectionProjectsService]), the marks of its skills
 * ([SkillMarkService]) and removals ([SkillRemovalService]). Its MANAGERs alone see and change its skills
 * ([requireSkillsManager]): the list names the organization's projects that use each skill and who installed it,
 * which the organization's other pages show its managers only. Installs are [SkillInstallController]'s, updates
 * [SkillUpdateController]'s; a project's own page lists the skills its phases may be given ([ProjectSkillsController]). A
 * refusal says why, with its code: `{message, code}` ([SkillRefusal]). A demo account's writes are refused before they get
 * here ([com.synder.cruise.security.domain.DemoAccount]).
 */
@RestController
@RequestMapping("/api/org/skills")
class OrgSkillsController(
    private val skillLibraryService: SkillLibraryService,
    private val collectionProjectsService: CollectionProjectsService,
    private val skillMarkService: SkillMarkService,
    private val skillRemovalService: SkillRemovalService,
) {
    @GetMapping
    fun list(): ResponseEntity<SkillLibraryResponse> = ResponseEntity.ok(skillLibraryService.list(requireSkillsManager()))

    /**
     * Makes a collection for all of the organization's projects (`{allProjects: true}`) or for `projectIds` only: a project
     * it is no longer for loses its phases' uses of the collection's skills.
     */
    @PutMapping("/collections/{id}/projects")
    @Audited(action = "share-skills", module = "skills")
    fun share(
        @PathVariable id: UUID,
        @RequestBody request: CollectionProjectsRequest,
    ): ResponseEntity<SkillCollectionResponse> {
        val orgId = requireSkillsManager()
        val shared = collectionProjectsService.share(orgId, id, accessOf(request.allProjects, request.projectIds))
        val projects = if (shared.allProjects) "all projects" else shared.projects.joinToString { it.name }.ifEmpty { "no project" }
        AuditNote.set("The skills of ${shared.name} are for $projects")
        return ResponseEntity.ok(shared)
    }

    /**
     * Marks a skill of a collection: `{needsTests, suggestedPhases}` — whether it is built around running tests, and the
     * phases suggested for it; either left out stays as it is.
     */
    @PutMapping("/collections/{id}/skills/{skillId}")
    @Audited(action = "mark-skill", module = "skills")
    fun mark(
        @PathVariable id: UUID,
        @PathVariable skillId: UUID,
        @RequestBody request: MarkSkillRequest,
    ): ResponseEntity<SkillCollectionResponse> {
        val orgId = requireSkillsManager()
        val marked = skillMarkService.mark(orgId, id, skillId, request)
        val skill = marked.skills.first { it.id == skillId.toString() }
        val phases = skill.suggestedPhases.joinToString(", ") { SkillPhases.titleOf(it) }.ifEmpty { "no phase" }
        AuditNote.set("Marked ${skill.name} of ${marked.name}: ${if (skill.needsTests) "runs tests" else "runs no tests"}, suggested for $phases")
        return ResponseEntity.ok(marked)
    }

    /** Removes a collection: its files, its skills, and every phase's use of them. */
    @DeleteMapping("/collections/{id}")
    @Audited(action = "remove-skills", module = "skills")
    fun remove(
        @PathVariable id: UUID,
    ): ResponseEntity<Void> {
        val orgId = requireSkillsManager()
        val removed = skillRemovalService.remove(orgId, id)
        AuditNote.set("Removed the skills of ${removed.name}")
        return ResponseEntity.noContent().build()
    }

    @ExceptionHandler(SkillRefusal::class)
    fun refused(e: SkillRefusal): ResponseEntity<CodedErrorResponseDto> =
        ResponseEntity.status(e.status).body(CodedErrorResponseDto(message = e.message, code = e.code))
}
