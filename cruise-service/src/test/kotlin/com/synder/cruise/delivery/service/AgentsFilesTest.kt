package com.synder.cruise.delivery.service

import java.io.File
import java.nio.file.Files
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/** A clone's guide for agents: which file it is, and whose it is. */
class AgentsFilesTest {
    @TempDir lateinit var clone: File

    private val untracked = { _: String -> false }

    @Test
    fun `a clone's guide is its AGENTS_md, else its CLAUDE_md, else none`() {
        assertThat(AgentsFiles.find(clone, untracked)).isNull()

        File(clone, "CLAUDE.md").writeText("# claude")
        assertThat(AgentsFiles.find(clone, untracked)).isEqualTo(AgentsFiles.Found("CLAUDE.md", committed = false))

        File(clone, "AGENTS.md").writeText("# agents")
        assertThat(AgentsFiles.find(clone, untracked)).isEqualTo(AgentsFiles.Found("AGENTS.md", committed = false))
    }

    @Test
    fun `a guide git tracks is the repository's own, and one git cannot speak of counts as generated`() {
        File(clone, "AGENTS.md").writeText("# agents")

        assertThat(AgentsFiles.find(clone) { true }!!.source).isEqualTo("committed")
        assertThat(AgentsFiles.find(clone) { false }!!.source).isEqualTo("generated")
        assertThat(AgentsFiles.find(clone) { null }!!.source).isEqualTo("generated")
    }

    @Test
    fun `a link in the guide's place is no guide`() {
        val elsewhere = File(clone.parentFile, "elsewhere-${System.nanoTime()}.md").apply { writeText("# not the clone's") }
        Files.createSymbolicLink(File(clone, "AGENTS.md").toPath(), elsewhere.toPath())

        assertThat(AgentsFiles.find(clone, untracked)).isNull()
        elsewhere.delete()
    }
}
