package com.synder.cruise.delivery.controller

import com.synder.cruise.delivery.dto.ProjectMatchesResponse
import com.synder.cruise.delivery.service.ProjectLocatorService
import java.util.UUID
import org.springframework.http.ResponseEntity
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

/**
 * The project of a link from before projects had addresses ([ProjectLocatorService]), for the UI's redirect of `/delivery/{KEY}`
 * and `/chat/{id}`. Any member may ask; only the projects they reach are searched.
 */
@RestController
@RequestMapping("/api/projects")
class ProjectLocatorController(
    private val projectLocatorService: ProjectLocatorService,
) {
    /** `?issueKey=ACME-1` or `?chatId=<id>`: exactly one of them, else 400. */
    @GetMapping("/locate")
    fun locate(
        @RequestParam(required = false) issueKey: String?,
        @RequestParam(required = false) chatId: UUID?,
        authentication: Authentication,
    ): ResponseEntity<ProjectMatchesResponse> {
        val key = issueKey?.trim()?.takeIf { it.isNotEmpty() }
        val matches =
            when {
                key != null && chatId == null -> projectLocatorService.withTask(authentication.name, key)
                chatId != null && key == null -> projectLocatorService.withChat(authentication.name, chatId)
                else -> throw IllegalArgumentException("Name either an issueKey or a chatId")
            }
        return ResponseEntity.ok(ProjectMatchesResponse(matches))
    }
}
