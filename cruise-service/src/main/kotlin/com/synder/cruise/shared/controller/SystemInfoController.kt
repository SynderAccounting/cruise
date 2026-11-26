package com.synder.cruise.shared.controller

import com.synder.cruise.shared.dto.SystemInfoResponse
import java.lang.management.ManagementFactory
import java.time.Instant
import org.springframework.boot.info.BuildProperties
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/**
 * Exposes when the backend last (re)started and what build is running. Surfaced in the sidebar footer so
 * a restart — which aborts running agent sessions until the reconciler picks them back up — is visible
 * instead of guessed.
 */
@RestController
@RequestMapping("/api/system")
class SystemInfoController(
    /** Nullable: `bootRun` and the test context have no build-info.properties, only the real jar does. */
    private val buildProperties: BuildProperties?,
) {
    private val startedAt: Instant = Instant.ofEpochMilli(ManagementFactory.getRuntimeMXBean().startTime)

    @GetMapping("/info")
    fun getInfo(): ResponseEntity<SystemInfoResponse> =
        ResponseEntity.ok(
            SystemInfoResponse(
                startedAt = startedAt,
                version = buildProperties?.version,
                builtAt = buildProperties?.time,
            ),
        )
}
