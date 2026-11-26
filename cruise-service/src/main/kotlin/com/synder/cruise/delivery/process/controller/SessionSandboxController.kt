package com.synder.cruise.delivery.process.controller

import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.config.SessionSandboxSetting
import com.synder.cruise.delivery.process.SandboxProbe
import com.synder.cruise.delivery.process.SandboxProbeReport
import com.synder.cruise.delivery.process.SandboxSelfCheck
import com.synder.cruise.delivery.process.SandboxStatus
import com.synder.cruise.delivery.process.SystemPath
import com.synder.cruise.delivery.process.dto.SandboxPathLeftOut
import com.synder.cruise.delivery.process.dto.SessionSandboxResponse
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/**
 * The session sandbox's self-check on the platform admin panel ([SandboxSelfCheck]): what it found at the portal's start
 * or at the last Check again, and whether the setting is on — a platform ADMIN's alone, like every path under `/api/admin/`.
 * A check changes nothing but what this answers.
 */
@RestController
@RequestMapping("/api/admin/sandbox")
@PreAuthorize("hasRole('ADMIN')")
class SessionSandboxController(
    private val selfCheck: SandboxSelfCheck,
    private val probe: SandboxProbe,
    private val settings: DeliverySettingsResolver,
) {
    @GetMapping
    fun status(): SessionSandboxResponse = responseOf(selfCheck.status(), probe.last())

    /**
     * Runs the self-check again now — after the image or the container's security options changed — and, where the
     * sandbox can run, the deep check ([SandboxProbe]) through the launchers' own path.
     */
    @PostMapping("/check")
    fun check(): SessionSandboxResponse {
        val status = selfCheck.check()
        return responseOf(status, if (status.available) probe.run(status) else null)
    }

    private fun responseOf(
        status: SandboxStatus,
        report: SandboxProbeReport?,
    ): SessionSandboxResponse {
        val enabled = SessionSandboxSetting.isOn(settings)
        return SessionSandboxResponse(
            enabled = enabled,
            available = status.available,
            reason = status.reason,
            bwrap = status.bwrap,
            version = status.version,
            readOnly = status.system.map { if (it is SystemPath.Link) "${it.path} -> ${it.target}" else it.path },
            tools = status.tools.map { it.path },
            notMounted = status.notMounted.map { (path, reason) -> SandboxPathLeftOut(path, reason) },
            checkedAt = status.checkedAt,
            line = status.line(enabled),
            noNestedUserns = status.noNestedUserns,
            nestedUsernsNote = status.nestedUsernsNote,
            reposBase = settings.reposBase(DEFAULT_BASE),
            checks = report?.checks.orEmpty(),
            checksRanAt = report?.ranAt,
        )
    }

    private companion object {
        const val DEFAULT_BASE = "/opt/repos"
    }
}
