package com.synder.cruise.sources

/** How many of an issue's newest comments each reader asks Jira for. */
data class JiraCommentReads(
    /** The ticket's discussion an analysis or Implement prompt is given. */
    val phaseContext: Int,
    /** What the Jira sync reads to find the answer to an open QA clarification. */
    val clarification: Int,
    val reworkTriage: Int,
    val qaRework: Int,
    /** A bug's discussion a bug-fix session is given. */
    val qaBugfix: Int,
) {
    internal fun toJson(): Map<String, Any> =
        linkedMapOf(
            "phaseContext" to phaseContext,
            "clarification" to clarification,
            "reworkTriage" to reworkTriage,
            "qaRework" to qaRework,
            "qaBugfix" to qaBugfix,
        )
}
