package com.synder.cruise.security.controller

import com.synder.cruise.audit.Audited
import com.synder.cruise.security.dto.ProjectPeopleResponse
import com.synder.cruise.security.dto.ProjectPersonChange
import com.synder.cruise.security.dto.ProjectPersonResponse
import com.synder.cruise.security.service.MembershipRefusal
import com.synder.cruise.security.service.ProjectPeopleService
import com.synder.cruise.shared.dto.CodedErrorResponseDto
import java.util.UUID
import org.springframework.http.ResponseEntity
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PatchMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/**
 * A project's People page ([ProjectPeopleService]): who in the organization reaches the request's project, and their
 * access and roles there changed — for the organization's MANAGERs, and the project's PROJECT_MANAGERs and LEADs, as the
 * request's rights carry them for the request's project alone. It takes no project from the client. The organization's own
 * Members page stays a MANAGER's (`/api/org/members`). Refusals with a reason carry its code: `{message, code}` — `SELF`,
 * `ORG_MANAGER`, `LEAD_ACCESS`, `LEAD_ROLES`, `NOT_FOUND`.
 */
@RestController
@RequestMapping("/api/project/people")
@PreAuthorize("hasAnyRole('MANAGER', 'PROJECT_MANAGER', 'LEAD')")
class ProjectPeopleController(
    private val projectPeopleService: ProjectPeopleService,
) {
    @GetMapping
    fun list(): ResponseEntity<ProjectPeopleResponse> = ResponseEntity.ok(projectPeopleService.list())

    @PatchMapping("/{userId}")
    @Audited(action = "update-project-access", module = "members")
    fun update(
        @PathVariable userId: UUID,
        @RequestBody change: ProjectPersonChange,
    ): ResponseEntity<ProjectPersonResponse> = ResponseEntity.ok(projectPeopleService.update(userId, change))

    @ExceptionHandler(MembershipRefusal::class)
    fun refused(e: MembershipRefusal): ResponseEntity<CodedErrorResponseDto> =
        ResponseEntity.status(e.status).body(CodedErrorResponseDto(message = e.message, code = e.code))
}
