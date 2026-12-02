package com.synder.cruise.skills.service

/**
 * A `SKILL.md` found in a collection: the [name] a session invokes it by, its [description], its folder ([path], empty for
 * the collection's root) and whether it runs scripts. [error] says why it cannot be used; null when it can.
 */
data class ScannedSkill(
    val name: String,
    val description: String?,
    val path: String,
    val hasScripts: Boolean,
    val error: String? = null,
) {
    val usable: Boolean get() = error == null
}
