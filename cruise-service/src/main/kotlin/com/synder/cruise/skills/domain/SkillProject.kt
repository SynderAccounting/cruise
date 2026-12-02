package com.synder.cruise.skills.domain

import java.util.UUID

/** A project a collection of skills is for, as the Skills page names it. */
data class SkillProject(
    val id: UUID,
    val name: String,
)
