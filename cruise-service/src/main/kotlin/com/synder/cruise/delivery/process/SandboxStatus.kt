package com.synder.cruise.delivery.process

import com.synder.cruise.delivery.config.DeliverySettingKeys
import java.io.File
import java.time.Instant

/** What the session sandbox's self-check found on this server ([SandboxSelfCheck]). */
data class SandboxStatus(
    /** Whether a sandboxed run starts here: bwrap is installed and its probe ran. */
    val available: Boolean,
    /** Why not, in bwrap's own words where it said any; null when [available]. */
    val reason: String?,
    /** The bwrap that ran, when one was found. */
    val bwrap: String? = null,
    /** What `bwrap --version` said. */
    val version: String? = null,
    /** The system's directories every sandbox shows read-only. */
    val system: List<SystemPath> = emptyList(),
    /** The tools found outside them, read-only in every sandbox. */
    val tools: List<File> = emptyList(),
    /** Tool paths found and left out of every sandbox, each with why. */
    val notMounted: Map<String, String> = emptyMap(),
    /** Whether every sandbox forbids a user namespace inside it (`--disable-userns`): bwrap takes it, and it ran with it. */
    val noNestedUserns: Boolean = false,
    /** Why it does not, when bwrap is too old for it or the probe could not run with it; null otherwise. */
    val nestedUsernsNote: String? = null,
    val checkedAt: Instant = Instant.now(),
) {
    /** The status as one log line, [enabled] being whether `delivery.session-sandbox` is on. */
    fun line(enabled: Boolean): String {
        val setting = "${DeliverySettingKeys.SESSION_SANDBOX} is ${if (enabled) "on" else "off"}"
        if (!available) {
            val consequence = if (enabled) " — every agent run is refused until it is fixed or the setting is off" else ""
            return "Session sandbox: not available: $reason; $setting$consequence"
        }
        val readOnly = system.joinToString(" ") { if (it is SystemPath.Link) "${it.path}->${it.target}" else it.path }
        val extra = tools.joinToString(" ") { it.path }.ifEmpty { "none" }
        val left = notMounted.entries.joinToString("; ") { "${it.key} (${it.value})" }.ifEmpty { "none" }
        val nested = if (noNestedUserns) "refused" else "allowed (${nestedUsernsNote ?: "not checked"})"
        return "Session sandbox: available — $version at $bwrap; read-only: $readOnly; tools: $extra; not mounted: $left; " +
            "nested user namespaces: $nested; $setting"
    }
}
