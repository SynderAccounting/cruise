package com.synder.cruise.skills.domain

/**
 * Whether a collection's files are in place, or a skill can be used by a session: READY; FAILED, with the reason beside it,
 * when it cannot.
 */
enum class SkillStatus {
    READY,
    FAILED,
}
