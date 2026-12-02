package com.synder.cruise.skills.service

/** What a collection's files hold: its [skills], by folder, and whether its root has a setup script ([needsSetup]). */
data class SkillScan(
    val skills: List<ScannedSkill>,
    val needsSetup: Boolean,
)
