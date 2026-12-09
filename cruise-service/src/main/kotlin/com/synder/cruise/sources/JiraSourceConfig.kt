package com.synder.cruise.sources

import com.fasterxml.jackson.databind.ObjectMapper

/**
 * What the portal reads from its Jira and how much of it — the part that differs from one Jira to the next. The
 * address and the account are integration settings of their own (`JIRA_URL`, `JIRA_EMAIL`, `JIRA_TOKEN`).
 */
data class JiraSourceConfig(
    val fields: JiraFieldIds,
    val comments: JiraCommentReads,
    val images: AttachmentLimits,
    val retry: RetryPolicy,
) {
    internal fun toJson(): Map<String, Any> =
        linkedMapOf(
            "fields" to fields.toJson(),
            "comments" to comments.toJson(),
            "images" to images.toJson(),
            "retry" to retry.toJson(),
        )

    internal companion object {
        private val CUSTOM_FIELD = Regex("""customfield_\d+""")

        fun parse(
            json: String,
            mapper: ObjectMapper,
        ): JiraSourceConfig =
            ConfigReader.read(SourceSettingKeys.JIRA, json, mapper) {
                JiraSourceConfig(
                    fields = obj("fields") { readFields() },
                    comments = obj("comments") { readComments() },
                    images =
                        obj("images") {
                            AttachmentLimits(maxCount = int("maxCount", 0..100), maxBytes = long("maxBytes", 1L..104_857_600L))
                        },
                    retry = obj("retry") { RetryPolicy.read(this) },
                )
            }

        private fun ConfigReader.readFields(): JiraFieldIds {
            // Empty: this Jira has no such field (a new organization's starting value) — nothing is read for it.
            fun id(name: String) = matchingOrEmpty(name, CUSTOM_FIELD, "customfield_10000")
            return JiraFieldIds(
                qa = id("qa"),
                // Added after organizations were made: one that never named it has no PO field.
                po = optional("po") { matchingOrEmpty(it, CUSTOM_FIELD, "customfield_10000") }.orEmpty(),
                score = id("score"),
                flagged = id("flagged"),
                affectedProducts = id("affectedProducts"),
                affectedProjects = id("affectedProjects"),
                testServer = id("testServer"),
                teamEffort = id("teamEffort"),
                migrationConfig = id("migrationConfig"),
            )
        }

        private fun ConfigReader.readComments(): JiraCommentReads {
            val range = 1..100
            return JiraCommentReads(
                phaseContext = int("phaseContext", range),
                clarification = int("clarification", range),
                reworkTriage = int("reworkTriage", range),
                qaRework = int("qaRework", range),
                qaBugfix = int("qaBugfix", range),
            )
        }
    }
}
