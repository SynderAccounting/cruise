package com.synder.cruise.delivery.domain

/**
 * What an external QA agent may say about a task in a QA phase.
 *
 * [PASSED] and [FAILED] are verdicts on a tested build and need a deployed environment. [NEED_HUMAN] and
 * [NEED_CLARIFICATION] are hand-overs — "I cannot do this one" and "I cannot start until someone answers" —
 * and need nothing deployed: an agent that could not deploy is exactly the agent that says them.
 */
object QaVerdict {
    const val PASSED = "PASSED"
    const val FAILED = "FAILED"
    const val NEED_HUMAN = "NEED_HUMAN"
    const val NEED_CLARIFICATION = "NEED_CLARIFICATION"

    val ALL: List<String> = listOf(PASSED, FAILED, NEED_HUMAN, NEED_CLARIFICATION)

    /** A verdict on a tested build, as opposed to a hand-over. */
    fun isTestVerdict(resolution: String): Boolean = resolution == PASSED || resolution == FAILED
}
