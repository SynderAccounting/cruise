package com.synder.cruise.skills.controller

import com.synder.cruise.audit.AuditNote
import com.synder.cruise.audit.Audited
import com.synder.cruise.shared.dto.CodedErrorResponseDto
import com.synder.cruise.skills.dto.SkillCollectionResponse
import com.synder.cruise.skills.dto.SkillLibraryResponse
import com.synder.cruise.skills.dto.SkillUpdatePreviewResponse
import com.synder.cruise.skills.dto.UpdateSkillsRequest
import com.synder.cruise.skills.service.SkillCheckService
import com.synder.cruise.skills.service.SkillRefusal
import com.synder.cruise.skills.service.SkillUpdatePreviewService
import com.synder.cruise.skills.service.SkillUpdateService
import com.synder.cruise.skills.service.UploadedArchive
import java.util.UUID
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.multipart.MultipartHttpServletRequest

/**
 * Collections updated on the organization's Skills page: a check for updates of every collection fetched from a source
 * ([SkillCheckService]), what an update would bring before it applies ([SkillUpdatePreviewService]), and the update
 * ([SkillUpdateService]) — a collection installed from GitHub fetched again at the commit its preview read, an uploaded one
 * replaced by a fixed archive. The organization's managers do it ([requireSkillsManager]); a refusal says why, with its code:
 * `{message, code}` ([SkillRefusal]). A fixed archive is read only once its sender is known to manage the organization's
 * skills, as an install's is ([SkillInstallController]).
 */
@RestController
@RequestMapping("/api/org/skills")
class SkillUpdateController(
    private val skillUpdateService: SkillUpdateService,
    private val skillUpdatePreviewService: SkillUpdatePreviewService,
    private val skillCheckService: SkillCheckService,
) {
    /** Reads the newest commit of every collection fetched from a source, installing nothing; the library, with what could not be read. */
    @PostMapping("/collections/check")
    fun check(): ResponseEntity<SkillLibraryResponse> = ResponseEntity.ok(skillCheckService.check(requireSkillsManager()))

    /** What an update of a collection fetched from its source would bring, changing nothing. */
    @PostMapping("/collections/{id}/update/preview")
    fun preview(
        @PathVariable id: UUID,
    ): ResponseEntity<SkillUpdatePreviewResponse> = ResponseEntity.ok(skillUpdatePreviewService.preview(requireSkillsManager(), id, upload = null))

    /** What replacing an uploaded collection's files with a fixed archive (`file`) would bring, changing nothing. */
    @PostMapping("/collections/{id}/update/preview", consumes = [MediaType.MULTIPART_FORM_DATA_VALUE])
    fun previewArchive(
        @PathVariable id: UUID,
        request: MultipartHttpServletRequest,
    ): ResponseEntity<SkillUpdatePreviewResponse> {
        val orgId = requireSkillsManager()
        return ResponseEntity.ok(skillUpdatePreviewService.preview(orgId, id, uploadOf(request.getFile(FILE))))
    }

    /** Fetches a collection from its source again at `ref`, the commit its update's preview read, and swaps its files: `{ref}`. */
    @PostMapping("/collections/{id}/update")
    @Audited(action = "update-skills", module = "skills")
    fun update(
        @PathVariable id: UUID,
        @RequestBody(required = false) request: UpdateSkillsRequest?,
    ): ResponseEntity<SkillCollectionResponse> = updated(requireSkillsManager(), id, upload = null, ref = request?.ref)

    /** Replaces an uploaded collection's files with a fixed archive (`file`): its skills still found keep their phases. */
    @PostMapping("/collections/{id}/update", consumes = [MediaType.MULTIPART_FORM_DATA_VALUE])
    @Audited(action = "update-skills", module = "skills")
    fun updateArchive(
        @PathVariable id: UUID,
        request: MultipartHttpServletRequest,
    ): ResponseEntity<SkillCollectionResponse> {
        val orgId = requireSkillsManager()
        return updated(orgId, id, uploadOf(request.getFile(FILE)), ref = null)
    }

    @ExceptionHandler(SkillRefusal::class)
    fun refused(e: SkillRefusal): ResponseEntity<CodedErrorResponseDto> =
        ResponseEntity.status(e.status).body(CodedErrorResponseDto(message = e.message, code = e.code))

    private fun updated(
        orgId: UUID,
        id: UUID,
        upload: UploadedArchive?,
        ref: String?,
    ): ResponseEntity<SkillCollectionResponse> {
        val updated = skillUpdateService.update(orgId, id, upload, ref)
        AuditNote.set("Updated the skills of ${updated.name}: ${updated.skills.size} skills${updated.sourceRef?.let { " at $it" }.orEmpty()}")
        return ResponseEntity.ok(updated)
    }
}
