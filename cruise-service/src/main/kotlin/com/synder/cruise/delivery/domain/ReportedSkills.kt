package com.synder.cruise.delivery.domain

import java.time.Instant

/**
 * What an external agent last said it has ([DeliveryAgent.reportedSkills]): the [names] of its skills — personal and project
 * skills by name, a plugin's as `plugin:skill` — and the [engine] id it runs on, said [at].
 */
data class ReportedSkills(
    val names: List<String>,
    val engine: String?,
    val at: Instant,
) {
    /** Of [skills], the names of library skills, those the agent did not report: matching ignores case, and `plugin:skill` is `skill`. */
    fun lacks(skills: List<String>): List<String> {
        val have = names.flatMapTo(mutableSetOf()) { listOf(it.lowercase(), it.substringAfterLast(':').lowercase()) }
        return skills.filter { it.lowercase() !in have }
    }

    companion object {
        /** The most names a report keeps, and the most characters of each. */
        const val MAX_NAMES = 500
        const val MAX_NAME_LENGTH = 200

        /** What [agent] last said; null until it reported. */
        fun of(agent: DeliveryAgent): ReportedSkills? =
            agent.skillsReportedAt?.let { at ->
                ReportedSkills(
                    agent.reportedSkills
                        .orEmpty()
                        .lines()
                        .filter { it.isNotEmpty() },
                    agent.reportedEngine,
                    at,
                )
            }

        /** [names] as a report keeps them: control characters dropped, blanks left out, each cut at [MAX_NAME_LENGTH], [MAX_NAMES] at most. */
        fun kept(names: List<String?>?): List<String> =
            names
                .orEmpty()
                .asSequence()
                .filterNotNull()
                .map { name ->
                    name
                        .filterNot(Char::isISOControl)
                        .trim()
                        .take(MAX_NAME_LENGTH)
                        .trim()
                }.filter { it.isNotEmpty() }
                .distinct()
                .take(MAX_NAMES)
                .toList()
    }
}
