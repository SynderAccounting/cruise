package com.synder.cruise.delivery.service

import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** The CLI's commands for a chat's turn and its summary: the chat's model, its tools, its session. */
class ChatCommandsTest {
    private val session = UUID.fromString("00000000-0000-4000-8000-000000000001")

    private fun turn(
        model: String? = null,
        editMode: Boolean = false,
        resume: Boolean = false,
        readDirs: List<String> = emptyList(),
    ) = ChatSessionRunner.turnCommand(
        "claude",
        model,
        editMode,
        maxTurns = 30,
        readDirs = readDirs,
        resume = resume,
        sessionId = session,
        message = "hi",
    )

    @Test
    fun `a chat started on a model runs every turn on it`() {
        val first = turn(model = "model-a")
        val later = turn(model = "model-a", resume = true)

        assertThat(first[first.indexOf("--model") + 1]).isEqualTo("model-a")
        assertThat(later[later.indexOf("--model") + 1]).isEqualTo("model-a")
    }

    @Test
    fun `a chat that named no model passes none - the CLI takes its own, as before`() {
        assertThat(turn()).doesNotContain("--model")
        assertThat(turn(model = " ")).doesNotContain("--model")
        assertThat(ChatSessionRunner.summaryCommand("claude", null, "sum up")).doesNotContain("--model")
    }

    @Test
    fun `a read-only turn gets the read tools and no permission bypass, an edit turn the file tools too`() {
        val read = turn()
        val edit = turn(editMode = true)

        assertThat(read[read.indexOf("--allowedTools") + 1]).isEqualTo("Read Grep Glob LS WebSearch WebFetch")
        assertThat(read).doesNotContain("--dangerously-skip-permissions")
        assertThat(edit[edit.indexOf("--allowedTools") + 1]).isEqualTo("Read Grep Glob LS WebSearch WebFetch Edit Write MultiEdit")
        assertThat(edit).contains("--dangerously-skip-permissions")
    }

    @Test
    fun `the first turn starts the chat's session, a later one resumes it, and the message is the prompt`() {
        val first = turn(readDirs = listOf("/repos/web"))
        val later = turn(resume = true)

        assertThat(first.first()).isEqualTo("claude")
        assertThat(first[first.indexOf("--session-id") + 1]).isEqualTo(session.toString())
        assertThat(first).doesNotContain("--resume")
        assertThat(first[first.indexOf("--add-dir") + 1]).isEqualTo("/repos/web")
        assertThat(first[first.indexOf("--max-turns") + 1]).isEqualTo("30")
        assertThat(first.takeLast(2)).containsExactly("-p", "hi")
        assertThat(later[later.indexOf("--resume") + 1]).isEqualTo(session.toString())
        assertThat(later).doesNotContain("--session-id")
    }

    @Test
    fun `a chat's summary is one turn of a session of its own, on the chat's model`() {
        val summary = ChatSessionRunner.summaryCommand("claude", "model-a", "sum up")

        assertThat(summary[summary.indexOf("--model") + 1]).isEqualTo("model-a")
        assertThat(summary[summary.indexOf("--max-turns") + 1]).isEqualTo("1")
        assertThat(summary[summary.indexOf("--allowedTools") + 1]).isEqualTo("Read Grep Glob")
        assertThat(summary).contains("--session-id").doesNotContain("--resume")
        assertThat(summary.takeLast(2)).containsExactly("-p", "sum up")
    }
}
