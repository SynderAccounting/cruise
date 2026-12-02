package com.synder.cruise.skills.domain

import com.synder.cruise.delivery.domain.DeliveryPhase
import java.util.UUID

/** A skill as a project's [phase] gets it — offered or required ([mode]) — with what a page, a prompt and a link need of it. */
data class MappedSkill(
    val phase: DeliveryPhase,
    val mode: SkillMode,
    val skillId: UUID,
    val name: String,
    val description: String?,
    val collectionId: UUID,
    val collection: String,
    /** Its folder inside the collection; empty for the collection's root. */
    val path: String,
    val status: SkillStatus,
    val needsTests: Boolean,
    val hasScripts: Boolean,
) {
    /**
     * Whether a session can use it: installed, and — for one built around running tests — only while the project's sessions
     * run tests ([runTests]): its own instructions would otherwise win over the prompt's.
     */
    fun usable(runTests: Boolean): Boolean = status == SkillStatus.READY && (runTests || !needsTests)
}
