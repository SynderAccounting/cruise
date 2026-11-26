package com.synder.cruise.delivery.process.dto

import com.synder.cruise.delivery.process.SandboxCheck
import java.time.Instant

/** The session sandbox on this server, as Platform settings → Execution & paths shows it. */
data class SessionSandboxResponse(
    /** Whether `delivery.session-sandbox` is on: every agent run goes into the sandbox, or is refused. */
    val enabled: Boolean,
    /** Whether the self-check ran a sandbox here. */
    val available: Boolean,
    /** Why not, in bwrap's own words where it said any; null when [available]. */
    val reason: String?,
    val bwrap: String?,
    val version: String?,
    /** The system's directories every sandbox shows read-only — a link as `/bin -> usr/bin`. */
    val readOnly: List<String>,
    /** The tools found outside them, read-only in every sandbox. */
    val tools: List<String>,
    val notMounted: List<SandboxPathLeftOut>,
    val checkedAt: Instant,
    /** The self-check's line, as the server log has it. */
    val line: String,
    /** Whether every sandbox forbids a user namespace inside it, and why not when it does not. */
    val noNestedUserns: Boolean,
    val nestedUsernsNote: String?,
    /** The repositories' base, as the portal's setting names it: what the server's check script is run with. */
    val reposBase: String,
    /** The deep check's findings — a run as a project and as the root project, from the inside — once one ran; empty before. */
    val checks: List<SandboxCheck>,
    val checksRanAt: Instant?,
)
