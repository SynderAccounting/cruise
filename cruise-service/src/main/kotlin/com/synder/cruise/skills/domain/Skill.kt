package com.synder.cruise.skills.domain

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.util.UUID

/**
 * One `SKILL.md` of a collection: its [name] is what a session invokes it by and what its link in a project's Claude
 * directory is called. [path] is its folder inside the collection, empty for the collection's root. A skill that cannot be
 * used is FAILED, with the reason in [error]; an update keeps the row of a skill still found under its name, so the phases
 * that use it keep it, and so do the organization's managers' marks: [needsTests] and [suggestedPhases].
 *
 * No tenant filters the table: every read names the organization or the collection.
 */
@Entity
@Table(name = "skills")
class Skill(
    @Column(name = "org_id", nullable = false, updatable = false)
    val orgId: UUID,
    @Column(name = "collection_id", nullable = false, updatable = false)
    val collectionId: UUID,
    @Column(nullable = false, length = 120)
    var name: String,
    @Column(columnDefinition = "text")
    var description: String?,
    @Column(nullable = false, length = 500)
    var path: String,
    /** Whether it holds an executable file, or a `scripts/` or `bin/` folder: a session may run a program of it. */
    @Column(name = "has_scripts", nullable = false)
    var hasScripts: Boolean,
    /**
     * Whether it is built around running tests, as the organization's managers mark it: a phase leaves it out while the
     * project's sessions run none.
     */
    @Column(name = "needs_tests", nullable = false)
    var needsTests: Boolean = false,
    /** The phases the organization's managers suggest it for ([PhaseList]): their names, comma-separated; empty for none. */
    @Column(name = "suggested_phases", nullable = false, length = 100)
    var suggestedPhases: String = "",
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    var status: SkillStatus,
    @Column(columnDefinition = "text")
    var error: String? = null,
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(updatable = false, nullable = false)
    val id: UUID? = null,
)
