package com.synder.cruise.delivery.prompts.controller

import com.synder.cruise.delivery.prompts.PromptKey
import com.synder.cruise.delivery.prompts.PromptTemplateConflict
import com.synder.cruise.delivery.prompts.PromptTemplateInvalid
import com.synder.cruise.delivery.prompts.dto.BaseVersion
import com.synder.cruise.delivery.prompts.dto.PromptErrorResponse
import com.synder.cruise.delivery.prompts.dto.PromptInvalidResponse
import com.synder.cruise.delivery.prompts.dto.PromptLevel
import com.synder.cruise.delivery.prompts.dto.PromptPreviewRequest
import com.synder.cruise.delivery.prompts.dto.PromptPreviewResponse
import com.synder.cruise.delivery.prompts.dto.PromptTemplateRequest
import com.synder.cruise.delivery.prompts.dto.PromptTemplateVersionView
import com.synder.cruise.delivery.prompts.dto.PromptTemplateView
import com.synder.cruise.delivery.prompts.service.PromptTemplateService
import mu.KotlinLogging
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

private val logger = KotlinLogging.logger {}

/**
 * The Prompts pages' API ([PromptTemplateService]): `level=PROJECT` is the open project's (X-Cruise-Project), `level=ORG`
 * its organization's. Who may read and write which is the service's to say (403); a text that cannot be saved is a 400
 * `PROMPT_INVALID` listing every reason; a save or reset from a version that is no longer the level's own is a 409
 * `PROMPT_CONFLICT`.
 *
 * - `PUT /{key}?level=` `{ body, baseVersion? }` — see [PromptTemplateRequest].
 * - `DELETE /{key}?level=&baseVersion=` — `baseVersion` optional as on PUT: a number, or empty / `null` for "it had no text
 *   of its own"; left out, not checked.
 */
@RestController
@RequestMapping("/api/prompts")
class PromptTemplateController(
    private val promptTemplateService: PromptTemplateService,
) {
    @GetMapping
    fun list(
        @RequestParam level: PromptLevel,
    ): ResponseEntity<List<PromptTemplateView>> = ResponseEntity.ok(promptTemplateService.views(level))

    /** Read as a map, the one shape that tells `"baseVersion": null` from a body without it ([PromptTemplateRequest.of]). */
    @PutMapping("/{key}")
    fun save(
        @PathVariable key: PromptKey,
        @RequestParam level: PromptLevel,
        @RequestBody json: Map<String, Any?>,
    ): ResponseEntity<PromptTemplateView> {
        val request = PromptTemplateRequest.of(json)
        return ResponseEntity.ok(promptTemplateService.save(key, level, request.body, request.base))
    }

    @DeleteMapping("/{key}")
    fun reset(
        @PathVariable key: PromptKey,
        @RequestParam level: PromptLevel,
        @RequestParam(required = false) baseVersion: String?,
    ): ResponseEntity<PromptTemplateView> =
        ResponseEntity.ok(promptTemplateService.reset(key, level, baseVersion?.let { BaseVersion(PromptTemplateRequest.baseVersionOf(it)) }))

    @GetMapping("/{key}/history")
    fun history(
        @PathVariable key: PromptKey,
        @RequestParam level: PromptLevel,
    ): ResponseEntity<List<PromptTemplateVersionView>> = ResponseEntity.ok(promptTemplateService.history(key, level))

    @PostMapping("/{key}/preview")
    fun preview(
        @PathVariable key: PromptKey,
        @RequestBody request: PromptPreviewRequest,
    ): ResponseEntity<PromptPreviewResponse> = ResponseEntity.ok(promptTemplateService.preview(key, request))

    @ExceptionHandler(PromptTemplateConflict::class)
    fun conflict(e: PromptTemplateConflict): ResponseEntity<PromptErrorResponse> {
        logger.info { "prompts: refused — ${e.message}" }
        return ResponseEntity.status(HttpStatus.CONFLICT).body(PromptErrorResponse(PromptTemplateConflict.CODE, PromptTemplateConflict.MESSAGE))
    }

    @ExceptionHandler(PromptTemplateInvalid::class)
    fun invalid(e: PromptTemplateInvalid): ResponseEntity<PromptInvalidResponse> {
        logger.info { "prompts: refused — ${e.problems.joinToString(" ")}" }
        return ResponseEntity
            .status(HttpStatus.BAD_REQUEST)
            .body(PromptInvalidResponse(PromptTemplateInvalid.CODE, "The prompt cannot be saved", e.problems))
    }
}
