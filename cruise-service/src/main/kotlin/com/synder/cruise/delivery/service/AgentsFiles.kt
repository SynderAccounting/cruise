package com.synder.cruise.delivery.service

import com.synder.cruise.shared.files.AgentFiles
import java.io.File

/**
 * A repository's guide for agents, as its clone holds it: the root `AGENTS.md` — the name every agent CLI reads, Claude's,
 * Codex's and Gemini's alike — or, where the repository has only that, its `CLAUDE.md`.
 *
 * A guide is the repository's own when git tracks it ("committed"): the portal reads it and never writes it. Otherwise
 * the portal generated it ("generated"): a local file, kept out of every branch.
 */
object AgentsFiles {
    const val FILE = "AGENTS.md"

    /** What a repository set up for Claude alone commits. */
    const val LEGACY_FILE = "CLAUDE.md"

    const val COMMITTED = "committed"
    const val GENERATED = "generated"

    /** The guide a clone has: its [name], and whether git tracks it. */
    data class Found(
        val name: String,
        val committed: Boolean,
    ) {
        val source: String
            get() = if (committed) COMMITTED else GENERATED
    }

    /**
     * The guide [clone] has — `AGENTS.md` before `CLAUDE.md` — or null when it has neither. [tracked] says whether git
     * tracks a name there: true, false, or null when git could not say, which counts as not tracked.
     */
    fun find(
        clone: File,
        tracked: (String) -> Boolean?,
    ): Found? {
        val name = listOf(FILE, LEGACY_FILE).firstOrNull { AgentFiles.isFile(File(clone, it), clone) } ?: return null
        return Found(name, committed = tracked(name) == true)
    }

    /**
     * Whether git tracks [name] in [dir]'s checked-out tree: null when git could not say — no repository, a failed
     * command — so that nobody takes "could not say" for "not tracked".
     */
    fun tracked(
        git: GitExecutor,
        dir: File,
        name: String,
    ): Boolean? {
        val listed = git.run(dir, listOf("ls-files", "--", name))
        return if (listed.ok) listed.output.lineSequence().any { it.trim() == name } else null
    }
}
