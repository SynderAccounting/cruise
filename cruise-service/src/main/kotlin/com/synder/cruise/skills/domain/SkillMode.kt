package com.synder.cruise.skills.domain

/** How a phase gets a skill: offered, for the session to use when the task fits, or required in the phase. */
enum class SkillMode {
    OFFER,
    REQUIRE,
}
