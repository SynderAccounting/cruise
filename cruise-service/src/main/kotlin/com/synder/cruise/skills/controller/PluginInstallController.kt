package com.synder.cruise.skills.controller

import com.synder.cruise.audit.AuditNote
import com.synder.cruise.audit.Audited
import com.synder.cruise.security.Caller
import com.synder.cruise.shared.dto.CodedErrorResponseDto
import com.synder.cruise.skills.dto.InstallPluginRequest
import com.synder.cruise.skills.dto.MarketplaceRequest
import com.synder.cruise.skills.dto.MarketplaceResponse
import com.synder.cruise.skills.dto.PreviewPluginRequest
import com.synder.cruise.skills.dto.SkillCollectionResponse
import com.synder.cruise.skills.dto.SkillPreviewResponse
import com.synder.cruise.skills.service.MarketplaceService
import com.synder.cruise.skills.service.PluginSource
import com.synder.cruise.skills.service.SkillInstallService
import com.synder.cruise.skills.service.SkillMarks
import com.synder.cruise.skills.service.SkillRefusal
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/**
 * Claude Code plugins installed on the organization's Skills page: a marketplace on a public GitHub repository read for its
 * plugins ([MarketplaceService]), one plugin's skills read as an install reads them, and the install ([SkillInstallService])
 * — the plugin's skills only; its commands, agents, hooks and servers are never installed or run. The organization's
 * managers do it ([requireSkillsManager]); a refusal says why, with its code: `{message, code}` ([SkillRefusal]).
 */
@RestController
@RequestMapping("/api/org/skills")
class PluginInstallController(
    private val marketplaceService: MarketplaceService,
    private val skillInstallService: SkillInstallService,
) {
    /** The plugins a public GitHub repository's marketplace lists, installing nothing: `{url}`. */
    @PostMapping("/marketplace")
    fun marketplace(
        @RequestBody request: MarketplaceRequest,
    ): ResponseEntity<MarketplaceResponse> {
        val orgId = requireSkillsManager()
        return ResponseEntity.ok(marketplaceService.read(orgId, request.url.orEmpty()))
    }

    /** What a marketplace's plugin holds, read as an install reads it, installing nothing: `{url, plugin, name}`. */
    @PostMapping("/collections/plugin/preview")
    fun preview(
        @RequestBody request: PreviewPluginRequest,
    ): ResponseEntity<SkillPreviewResponse> {
        val orgId = requireSkillsManager()
        return ResponseEntity.ok(skillInstallService.preview(orgId, PluginSource.of(request.url.orEmpty(), request.plugin), request.name))
    }

    /**
     * Installs a marketplace's plugin's skills: `{url, plugin, name, ref, allProjects, projectIds, marks}` — the name the
     * plugin's when left out, at commit `ref`, the one its preview read, when given.
     */
    @PostMapping("/collections/plugin")
    @Audited(action = "install-skills", module = "skills")
    fun install(
        @RequestBody request: InstallPluginRequest,
    ): ResponseEntity<SkillCollectionResponse> {
        val orgId = requireSkillsManager()
        AuditNote.set("Install the skills of plugin ${request.plugin.orEmpty().take(SHOWN)} from ${request.url.orEmpty().take(SHOWN)}")
        val forProjects = accessOf(request.allProjects, request.projectIds)
        val marks = SkillMarks.byName(request.marks)
        val source = PluginSource.of(request.url.orEmpty(), request.plugin, request.ref)
        val installed = skillInstallService.install(orgId, source, request.name, forProjects, Caller.email(), marks)
        AuditNote.set(
            "Installed the skills of plugin ${source.plugin} as ${installed.name} from ${installed.sourceUrl.orEmpty()}" +
                "${installed.sourceRef?.let { " at $it" }.orEmpty()}: ${installed.skills.size} skills",
        )
        return ResponseEntity.status(HttpStatus.CREATED).body(installed)
    }

    @ExceptionHandler(SkillRefusal::class)
    fun refused(e: SkillRefusal): ResponseEntity<CodedErrorResponseDto> =
        ResponseEntity.status(e.status).body(CodedErrorResponseDto(message = e.message, code = e.code))
}
