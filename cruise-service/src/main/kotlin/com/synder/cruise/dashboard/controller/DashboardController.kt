package com.synder.cruise.dashboard.controller

import com.synder.cruise.dashboard.dto.DashboardConnections
import com.synder.cruise.dashboard.dto.DashboardNow
import com.synder.cruise.dashboard.dto.DashboardOverTime
import com.synder.cruise.dashboard.service.DashboardService
import com.synder.cruise.delivery.service.TaskOwner
import com.synder.cruise.security.domain.Roles
import java.time.LocalDate
import org.springframework.format.annotation.DateTimeFormat
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.core.userdetails.UserDetails
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.server.ResponseStatusException

/**
 * The Dashboard's three parts, asked for apart so each shows as soon as it is ready: [now], [connections] — the slow one:
 * it asks every outside service — and [overTime], which alone changes with the period.
 */
@RestController
@RequestMapping("/api/dashboard")
class DashboardController(
    private val dashboardService: DashboardService,
) {
    /** The unfinished tasks' counts and the ones waiting for a person. [mineName] is the caller's Jira display name, as the Delivery list takes it. */
    @GetMapping("/now")
    fun now(
        @RequestParam(required = false) mineName: String?,
        @AuthenticationPrincipal user: UserDetails,
    ): ResponseEntity<DashboardNow> = ResponseEntity.ok(dashboardService.now(TaskOwner(email = user.username, displayName = mineName)))

    @GetMapping("/connections")
    fun connections(
        @AuthenticationPrincipal user: UserDetails,
    ): ResponseEntity<DashboardConnections> {
        // The checks' details are for whoever changes the connections: the organization's managers, the project's Project Managers and Leads.
        val roles = (Roles.PROJECT_SETTINGS + Roles.MANAGER).map { "ROLE_$it" }
        val isManager = user.authorities.any { it.authority in roles }
        return ResponseEntity.ok(dashboardService.connections(isManager))
    }

    /** The period [from]–[to], both days included, in UTC; a [to] after today counts to today. */
    @GetMapping("/over-time")
    fun overTime(
        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) from: LocalDate,
        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) to: LocalDate,
    ): ResponseEntity<DashboardOverTime> {
        val end = minOf(to, dashboardService.today())
        if (from.isAfter(end)) {
            throw ResponseStatusException(HttpStatus.BAD_REQUEST, "The period's first day, $from, is after its last, $end")
        }
        if (from.isBefore(end.minusYears(DashboardService.LONGEST_PERIOD_YEARS))) {
            throw ResponseStatusException(
                HttpStatus.BAD_REQUEST,
                "The period is longer than ${DashboardService.LONGEST_PERIOD_YEARS} years — pick a later start",
            )
        }
        return ResponseEntity.ok(dashboardService.overTime(from, end))
    }
}
