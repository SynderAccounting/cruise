package com.synder.cruise.delivery.dto

/**
 * Lines of a QA agent's own log, for the task's Log tab. The fields of [AgentLogRequest] but the claim token, which a QA
 * agent never holds, plus the [phase] the lines are about: PREPARATION, TESTING or TEST_RESULT (`test-result` too), required
 * — a 409 when the task is in another, so lines about a phase approved meanwhile never land in the next one. [seq] is the
 * agent's own count of its chunks on the phase, and a chunk whose seq was already written is dropped. [chunk] is never
 * empty (400) and at most 64 KB as written (413).
 */
data class QaAgentLogRequest(
    val phase: String? = null,
    val seq: Long,
    val chunk: String,
)
