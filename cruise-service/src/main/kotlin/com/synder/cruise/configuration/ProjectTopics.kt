package com.synder.cruise.configuration

import java.util.UUID

/**
 * The WebSocket topics, each under the project its data belongs to: a task's live log, repository initialisation and a
 * chat's reply. A subscription is checked against the project in its topic, so following another project's
 * topic needs access to that project.
 */
object ProjectTopics {
    private const val PREFIX = "/topic/project/"
    private val SHAPE = Regex("^/topic/project/([^/]+)/(.+)$")

    fun taskLog(
        projectId: UUID,
        taskId: String,
    ) = "$PREFIX$projectId/delivery/$taskId/log"

    fun repoInit(projectId: UUID) = "$PREFIX$projectId/delivery/repo-init"

    fun chat(
        projectId: UUID,
        chatId: String,
    ) = "$PREFIX$projectId/chat/$chatId"

    /** [destination] read as one of the server's topics; null for any other spelling — no topic of the server's. */
    fun parse(destination: String): ProjectTopic? {
        val match = SHAPE.matchEntire(destination) ?: return null
        val project = canonical(match.groupValues[1]) ?: return null
        val rest = match.groupValues[2]
        return when {
            rest == "delivery/repo-init" -> ProjectTopic(project, chatId = null)
            rest.startsWith("delivery/") && rest.endsWith("/log") ->
                canonical(rest.removePrefix("delivery/").removeSuffix("/log"))?.let { ProjectTopic(project, chatId = null) }
            rest.startsWith("chat/") -> canonical(rest.removePrefix("chat/"))?.let { ProjectTopic(project, chatId = it) }
            else -> null
        }
    }

    /** [value] as a UUID only when written exactly as the server writes one. */
    private fun canonical(value: String): UUID? =
        try {
            UUID.fromString(value).takeIf { it.toString() == value }
        } catch (e: IllegalArgumentException) {
            // Not a UUID at all.
            null
        }
}
