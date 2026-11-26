package com.synder.cruise.delivery.external.service

/** Who runs a phase: this server, or an external agent (a named one, or whichever claims it first). */
data class ExecutorChoice(
    val external: Boolean,
    /** The only agent allowed to take it, or null for any agent enabled for the phase. */
    val agentName: String? = null,
) {
    /** This choice the way a setting or a task's assignment stores it: `local`, `external` or `external:<agent>`. */
    fun stored(): String =
        when {
            !external -> "local"
            agentName == null -> "external"
            else -> "external:$agentName"
        }

    companion object {
        val LOCAL = ExecutorChoice(external = false)
    }
}
