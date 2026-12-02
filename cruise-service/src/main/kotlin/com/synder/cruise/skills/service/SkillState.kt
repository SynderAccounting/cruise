package com.synder.cruise.skills.service

import com.synder.cruise.skills.domain.SkillStatus

/**
 * What a skill found in a collection's files is kept as: READY, or FAILED with the reason — the scan's, or a folder path too
 * long to keep — and its folder as kept.
 */
data class SkillState(
    val status: SkillStatus,
    val error: String?,
    val path: String,
) {
    companion object {
        /** The longest folder path a skill's row keeps. */
        const val MAX_PATH = 500

        /** [scanned] as it is kept. */
        fun of(scanned: ScannedSkill): SkillState {
            val error =
                when {
                    scanned.error != null -> scanned.error
                    scanned.path.length > MAX_PATH -> "Its folder's path is longer than $MAX_PATH characters"
                    else -> null
                }
            return SkillState(
                status = if (error == null) SkillStatus.READY else SkillStatus.FAILED,
                error = error,
                path = scanned.path.take(MAX_PATH),
            )
        }
    }
}
