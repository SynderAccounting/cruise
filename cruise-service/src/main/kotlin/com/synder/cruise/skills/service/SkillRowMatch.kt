package com.synder.cruise.skills.service

import com.synder.cruise.skills.domain.Skill
import java.util.Collections
import java.util.IdentityHashMap

/**
 * Which row of a collection each skill an update finds keeps: matched by name, in any case, and folder first, then by name
 * alone — so a skill that moved to another folder keeps its row, the phases that use it and its marks. A row is kept by one
 * skill at most; a row no skill keeps is removed. Each match is a look-up in a map, whatever the number of skills.
 */
class SkillRowMatch private constructor(
    private val byFolder: Map<String, Skill>,
    private val kept: Set<Skill>,
) {
    /** The row [found] keeps; null for a skill new to the collection. */
    fun rowOf(found: ScannedSkill): Skill? = byFolder[found.path]

    /** Whether [row] is kept by a skill found. */
    fun keeps(row: Skill): Boolean = row in kept

    companion object {
        /** The rows of [existing] each of [found] — one skill per folder — keeps. */
        fun of(
            existing: List<Skill>,
            found: List<ScannedSkill>,
        ): SkillRowMatch {
            val byNameAndFolder = existing.groupBy { it.name.lowercase() to it.path }
            val byName = existing.groupBy { it.name.lowercase() }
            val kept: MutableSet<Skill> = Collections.newSetFromMap(IdentityHashMap())
            val matched = HashMap<String, Skill>()
            for (scanned in found) {
                byNameAndFolder[scanned.name.lowercase() to scanned.path]?.firstOrNull { it !in kept }?.let {
                    matched[scanned.path] = it
                    kept += it
                }
            }
            for (scanned in found) {
                if (scanned.path in matched) continue
                byName[scanned.name.lowercase()]?.firstOrNull { it !in kept }?.let {
                    matched[scanned.path] = it
                    kept += it
                }
            }
            return SkillRowMatch(matched, kept)
        }
    }
}
