package com.synder.cruise.sources

/** Setting key per source connector: one JSON document per external service, edited under Settings → Sources. */
object SourceSettingKeys {
    const val JIRA = "sources.jira"
    const val GIT = "sources.git"
    const val FIGMA = "sources.figma"

    /** Not a connector: the collector's own config (whether it runs, how much it takes, which links are sources). */
    const val COLLECTOR = "sources.collector"

    const val CONFLUENCE = "sources.confluence"
    const val DATA_API = "sources.data-api"
    const val CLOUDWATCH = "sources.cloudwatch"

    /** Not a connector: whether phases read the snapshot besides the Jira excerpt. */
    const val PHASES = "sources.phases"

    val ALL: Set<String> = setOf(JIRA, GIT, FIGMA, COLLECTOR, CONFLUENCE, DATA_API, CLOUDWATCH, PHASES)

    /** Connectors nothing else depends on: a blank section, or `enabled` false, turns one off. */
    val OPTIONAL: Set<String> = setOf(CONFLUENCE, DATA_API, CLOUDWATCH)
}
