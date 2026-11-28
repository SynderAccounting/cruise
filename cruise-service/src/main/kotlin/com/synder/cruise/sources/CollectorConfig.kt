package com.synder.cruise.sources

import com.fasterxml.jackson.databind.ObjectMapper

/**
 * The source collector: whether it runs, how much it takes from each source, and which links in a ticket are sources.
 *
 * Off until [enabled]: then a Refresh on a task's Sources tab collects it, and with [collectOnPhaseStart] every phase start
 * of a task without a snapshot does too. How much a prompt reads stays the connectors' own setting — these are the
 * collector's limits, for a snapshot that takes far more than any prompt could carry.
 */
data class CollectorConfig(
    val enabled: Boolean,
    val collectOnPhaseStart: Boolean,
    /** Collections run at once, each on a thread of its own — never on a session's. */
    val threads: Int,
    /** How long a finished task keeps its snapshots: they hold customer data, and nothing reads them after. */
    val keepDaysAfterDone: Int,
    val jira: CollectorJiraLimits,
    val figma: CollectorFigmaLimits,
    /** What an agent's run may ask the collector for, on top of what the snapshot took. */
    val requests: SourceRequestLimits,
    val links: List<LinkRule>,
) {
    internal fun toJson(): Map<String, Any> =
        linkedMapOf(
            "enabled" to enabled,
            "collectOnPhaseStart" to collectOnPhaseStart,
            "threads" to threads,
            "keepDaysAfterDone" to keepDaysAfterDone,
            "jira" to jira.toJson(),
            "figma" to figma.toJson(),
            "requests" to requests.toJson(),
            "links" to links.map { it.toJson() },
        )

    internal companion object {
        fun parse(
            json: String,
            mapper: ObjectMapper,
        ): CollectorConfig =
            ConfigReader.read(SourceSettingKeys.COLLECTOR, json, mapper) {
                CollectorConfig(
                    enabled = bool("enabled"),
                    collectOnPhaseStart = bool("collectOnPhaseStart"),
                    threads = int("threads", 1..4),
                    keepDaysAfterDone = int("keepDaysAfterDone", 1..3_650),
                    jira =
                        obj("jira") {
                            CollectorJiraLimits(
                                attachments =
                                    obj("attachments") {
                                        AttachmentLimits(maxCount = int("maxCount", 0..500), maxBytes = long("maxBytes", 1L..524_288_000L))
                                    },
                                linkedIssues = int("linkedIssues", 0..100),
                            )
                        },
                    figma =
                        obj("figma") {
                            CollectorFigmaLimits(
                                links = int("links", 0..50),
                                screensPerLink = int("screensPerLink", 1..50),
                                screensPerRender = int("screensPerRender", 1..10),
                            )
                        },
                    requests =
                        obj("requests") {
                            SourceRequestLimits(
                                perExecution = int("perExecution", 0..200),
                                refreshesPerRun = optional("refreshesPerRun") { int(it, 0..20) },
                            )
                        },
                    links = list("links") { LinkRule(kind = oneOf("kind", LinkRule.KINDS), match = pattern("match")) },
                )
            }
    }
}
