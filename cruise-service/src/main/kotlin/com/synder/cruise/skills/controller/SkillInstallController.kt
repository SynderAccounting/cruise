package com.synder.cruise.skills.controller

import com.synder.cruise.audit.AuditNote
import com.synder.cruise.audit.Audited
import com.synder.cruise.security.Caller
import com.synder.cruise.shared.dto.CodedErrorResponseDto
import com.synder.cruise.skills.dto.InstallSkillsRequest
import com.synder.cruise.skills.dto.PreviewSkillsRequest
import com.synder.cruise.skills.dto.SkillCollectionResponse
import com.synder.cruise.skills.dto.SkillMarkRequest
import com.synder.cruise.skills.dto.SkillPreviewResponse
import com.synder.cruise.skills.service.ArchiveSource
import com.synder.cruise.skills.service.GitHubSource
import com.synder.cruise.skills.service.SkillInstallService
import com.synder.cruise.skills.service.SkillMarks
import com.synder.cruise.skills.service.SkillRefusal
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.multipart.MultipartHttpServletRequest
import tools.jackson.core.JacksonException
import tools.jackson.databind.json.JsonMapper

/**
 * Skills read and installed on the organization's Skills page ([SkillInstallService]): what a public GitHub repository or an
 * uploaded `.zip` holds, read as an install reads it, and the install. The organization's managers do it
 * ([requireSkillsManager]); a refusal says why, with its code: `{message, code}` ([SkillRefusal]).
 *
 * An upload is read only once its sender is known to manage the organization's skills: the multipart body is parsed lazily
 * (`spring.servlet.multipart.resolve-lazily`), and these endpoints take the request itself, reading its parts after
 * [requireSkillsManager] — a parameter bound from them would be read before the method runs.
 */
@RestController
@RequestMapping("/api/org/skills")
class SkillInstallController(
    private val skillInstallService: SkillInstallService,
    private val jsonMapper: JsonMapper,
) {
    /** What a public GitHub repository holds, read as an install reads it, installing nothing: `{url}`. */
    @PostMapping("/collections/preview")
    fun preview(
        @RequestBody request: PreviewSkillsRequest,
    ): ResponseEntity<SkillPreviewResponse> {
        val orgId = requireSkillsManager()
        return ResponseEntity.ok(skillInstallService.preview(orgId, GitHubSource.of(request.url.orEmpty())))
    }

    /** What an uploaded `.zip` (`file`, 50 MB at most) holds, installing nothing. */
    @PostMapping("/collections/archive/preview", consumes = [MediaType.MULTIPART_FORM_DATA_VALUE])
    fun previewArchive(request: MultipartHttpServletRequest): ResponseEntity<SkillPreviewResponse> {
        val orgId = requireSkillsManager()
        return ResponseEntity.ok(skillInstallService.preview(orgId, ArchiveSource.of(uploadOf(request.getFile(FILE)))))
    }

    /**
     * Installs a public GitHub repository's skills: `{url, name, ref, allProjects, projectIds, marks}`, the name the
     * repository's when left out, at commit `ref` — the one its preview read — when given, each skill marked as `marks` says.
     */
    @PostMapping("/collections")
    @Audited(action = "install-skills", module = "skills")
    fun install(
        @RequestBody request: InstallSkillsRequest,
    ): ResponseEntity<SkillCollectionResponse> {
        val orgId = requireSkillsManager()
        AuditNote.set("Install skills from ${request.url.orEmpty().take(SHOWN)}")
        val forProjects = accessOf(request.allProjects, request.projectIds)
        val marks = SkillMarks.byName(request.marks)
        val source = GitHubSource.of(request.url.orEmpty(), request.ref)
        val installed = skillInstallService.install(orgId, source, request.name, forProjects, Caller.email(), marks)
        AuditNote.set(installedNote(installed))
        return ResponseEntity.status(HttpStatus.CREATED).body(installed)
    }

    /**
     * Installs the skills of an uploaded `.zip` (`file`, 50 MB at most) as collection `name` — "Your own" when left out — for
     * all of the organization's projects, or with `allProjects` false for the `projectIds` given: one part of them,
     * comma-separated, or a part each. `marks`, a JSON list of `{skill, needsTests, suggestedPhases}`, marks its skills.
     */
    @PostMapping("/collections/archive", consumes = [MediaType.MULTIPART_FORM_DATA_VALUE])
    @Audited(action = "install-skills", module = "skills")
    fun installArchive(request: MultipartHttpServletRequest): ResponseEntity<SkillCollectionResponse> {
        val orgId = requireSkillsManager()
        val file = request.getFile(FILE)
        AuditNote.set("Install skills from the archive ${file?.originalFilename.orEmpty().take(SHOWN)}")
        val forProjects = accessOf(request.getParameter(ALL_PROJECTS)?.toBooleanStrictOrNull(), formIdsOf(request.getParameterValues(PROJECT_IDS)))
        val marks = SkillMarks.byName(marksOf(request.getParameter(MARKS)))
        val source = ArchiveSource.of(uploadOf(file))
        val installed = skillInstallService.install(orgId, source, request.getParameter(NAME), forProjects, Caller.email(), marks)
        AuditNote.set(installedNote(installed))
        return ResponseEntity.status(HttpStatus.CREATED).body(installed)
    }

    @ExceptionHandler(SkillRefusal::class)
    fun refused(e: SkillRefusal): ResponseEntity<CodedErrorResponseDto> =
        ResponseEntity.status(e.status).body(CodedErrorResponseDto(message = e.message, code = e.code))

    /** The archive form's `marks` part, a JSON list; none when it has none. */
    private fun marksOf(text: String?): List<SkillMarkRequest?> {
        if (text.isNullOrBlank()) return emptyList()
        return try {
            jsonMapper.readValue(text, Array<SkillMarkRequest?>::class.java).toList()
        } catch (e: JacksonException) {
            throw SkillRefusal.badMark("The marks are not a list of {skill, needsTests, suggestedPhases}").apply { initCause(e) }
        }
    }

    private fun installedNote(installed: SkillCollectionResponse) =
        "Installed the skills of ${installed.name} from ${installed.sourceUrl.orEmpty()}" +
            "${installed.sourceRef?.let { " at $it" }.orEmpty()}: ${installed.skills.size} skills"

    private companion object {
        /** The archive form's other parts: the collection's name, the projects it is for, and its skills' marks. */
        const val NAME = "name"
        const val ALL_PROJECTS = "allProjects"
        const val PROJECT_IDS = "projectIds"
        const val MARKS = "marks"
    }
}
