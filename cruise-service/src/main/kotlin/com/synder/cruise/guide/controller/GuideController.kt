package com.synder.cruise.guide.controller

import com.synder.cruise.guide.GuideResponse
import com.synder.cruise.guide.GuideSettings
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/** The guide's server-written parts: read by every signed-in person, since everyone reads the guide. */
@RestController
@RequestMapping("/api/guide")
@PreAuthorize("isAuthenticated()")
class GuideController(
    private val guide: GuideSettings,
) {
    @GetMapping
    fun get(): GuideResponse = GuideResponse(cliInstall = guide.cliInstall())
}
