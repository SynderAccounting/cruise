package com.synder.cruise.skills.dto

/**
 * What of a Claude Code plugin Cruise does not install or run — only its skills reach a session — as its preview counts it:
 * its [commands] and [agents] (their files), whether it has [hooks], its [mcpServers], and its [other] parts by what they
 * are ("LSP servers", "output styles", "themes", "monitors"). Their files stay with the plugin's, and nothing loads them.
 */
data class LeftOutResponse(
    val commands: Int,
    val agents: Int,
    val hooks: Boolean,
    val mcpServers: Int,
    val other: List<String>,
)
