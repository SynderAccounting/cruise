package com.synder.cruise.skills.domain

/**
 * Where a collection of skills came from: a public GitHub repository at a pinned commit, a Claude Code plugin a marketplace
 * on GitHub lists, or an uploaded archive.
 */
enum class SkillSourceType {
    GITHUB,
    ARCHIVE,
    PLUGIN,
}
