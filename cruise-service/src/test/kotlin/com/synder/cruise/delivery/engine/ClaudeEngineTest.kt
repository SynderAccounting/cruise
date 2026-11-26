package com.synder.cruise.delivery.engine

import com.synder.cruise.integration.CredentialResolver
import java.util.UUID
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock

class ClaudeEngineTest {
    private val engine = ClaudeEngine({}) { "claude" }

    /** A session's sign-in is its project's ([ClaudeProcessEnvironment]): the engine hands the environment over, as it is. */
    @Test
    fun `the session's environment is handed to the project's Claude environment`() {
        val handed = mutableListOf<MutableMap<String, String>>()
        val environment = mutableMapOf("PATH" to "/usr/bin")

        ClaudeEngine({ handed += it }) { "claude" }.injectAuthEnv(environment, mock(CredentialResolver::class.java), AuthMethod.SUBSCRIPTION)

        assertSame(environment, handed.single())
    }

    @Test
    fun `buildCommand omits --model when model is null`() {
        val cmd = engine.buildCommand("hi", model = null, maxTurns = 100)
        assertEquals("claude", cmd.first())
        assertTrue("--model" !in cmd)
        assertTrue(cmd.containsAll(listOf("--output-format", "stream-json", "-p", "hi")))
    }

    @Test
    fun `buildCommand includes --model when set`() {
        val cmd = engine.buildCommand("hi", model = "opus", maxTurns = 50)
        val i = cmd.indexOf("--model")
        assertTrue(i >= 0 && cmd[i + 1] == "opus")
        assertEquals("50", cmd[cmd.indexOf("--max-turns") + 1])
    }

    /** A hand-over reads the code and answers; it must not be able to run a command, change a file, commit or push. */
    @Test
    fun `a read-only command allows the read tools only, reads the given directories, and never skips permissions`() {
        val cmd = engine.buildReadOnlyCommand("hi", model = "opus", maxTurns = 40, readDirs = listOf("/repos/a", "/repos/b"))!!

        assertTrue("--dangerously-skip-permissions" !in cmd)
        assertEquals("Read Grep Glob LS", cmd[cmd.indexOf("--allowedTools") + 1])
        assertEquals(listOf("/repos/a", "/repos/b"), cmd.indices.filter { cmd[it] == "--add-dir" }.map { cmd[it + 1] })
        assertTrue(cmd.containsAll(listOf("--model", "opus", "--output-format", "stream-json", "-p", "hi")))
        assertEquals("40", cmd[cmd.indexOf("--max-turns") + 1])
        assertTrue(engine.supportsReadOnly)
    }

    /** The log keeps 500 characters of the answer; whoever asked for it gets all of it. */
    @Test
    fun `resultText is the whole final answer of a result event, and nothing for other events`() {
        val answer = "x".repeat(2_000)
        val result = """{"type":"result","subtype":"success","result":"$answer"}"""

        assertEquals(answer, engine.resultText(result))
        assertNull(engine.resultText("""{"type":"assistant","message":{"content":[{"type":"text","text":"hello"}]}}"""))
        assertNull(engine.resultText("plain log"))
        assertNull(engine.resultText("""{"type":"result","subtype":"error_max_turns"}"""))
    }

    @Test
    fun `formatOutputLine renders assistant text with Claude prefix`() {
        val line = """{"type":"assistant","message":{"content":[{"type":"text","text":"hello"}]}}"""
        assertTrue(engine.formatOutputLine(line).contains("[Claude] hello"))
    }

    @Test
    fun `formatOutputLine passes through non-JSON`() {
        assertEquals("plain log", engine.formatOutputLine("plain log"))
    }

    /** The snapshot of the task's sources: readable beside the repository, and nothing else about the session changes. */
    @Test
    fun `a session that reads a snapshot gets it as a working directory of its own`() {
        val cmd = engine.buildCommand("hi", model = null, maxTurns = 100, readDirs = listOf("/opt/repos/.sources/ACME-1/snap-2"))

        assertEquals("/opt/repos/.sources/ACME-1/snap-2", cmd[cmd.indexOf("--add-dir") + 1])
        assertTrue("--dangerously-skip-permissions" in cmd)
        assertEquals(engine.buildCommand("hi", null, 100), cmd.filterIndexed { i, a -> a != "--add-dir" && cmd.getOrNull(i - 1) != "--add-dir" })
    }

    /** A session's output is watched through the engine ([ClaudeCreditWatch]): the environment and the task go to the watch. */
    @Test
    fun `a session is watched with its environment and its task`() {
        val watched = mutableListOf<Pair<Map<String, String>, UUID?>>()
        val watch =
            object : RunWatch {
                override fun line(rawLine: String): String? = null

                override fun ended(failed: Boolean) = Unit
            }
        val taskId = UUID.randomUUID()

        val answered =
            ClaudeEngine(
                {},
                { environment, task -> watch.also { watched += environment to task } },
            ) { "claude" }.watch(mapOf("A" to "b"), taskId)

        assertSame(watch, answered)
        assertEquals(listOf(mapOf("A" to "b") to taskId), watched)
        assertNull(engine.watch(mapOf("A" to "b"), taskId))
    }

    /**
     * The CLI's own word on a run — what may pause a subscription — against the agent's: a credit error printed as the
     * result, on stderr, as an API retry or as an assistant error is the CLI's, field by field; the agent's text, a tool's
     * output, a hook's output and the answer of a run that succeeded are not, whatever they quote.
     */
    @Test
    fun `the CLI's own lines about a run are told from the agent's work`() {
        val quoted = "Credit balance is too low"

        assertEquals(listOf(quoted), ClaudeEngine.cliReport(quoted)?.fields)
        val result = ClaudeEngine.cliReport("""{"type":"result","subtype":"success","is_error":true,"result":"$quoted"}""")
        assertEquals(listOf(quoted), result?.fields)
        assertEquals(quoted, result?.words)
        val assistant =
            ClaudeEngine.cliReport("""{"type":"assistant","error":"billing_error","message":{"content":[{"type":"text","text":"$quoted"}]}}""")
        assertEquals(listOf("billing_error", quoted), assistant?.fields)
        assertEquals(quoted, assistant?.words)
        val retry = ClaudeEngine.cliReport("""{"type":"system","subtype":"api_retry","attempt":1,"error_status":400,"error":"billing_error"}""")
        assertEquals(listOf("400", "billing_error"), retry?.fields)
        val noText = ClaudeEngine.cliReport("""{"type":"result","is_error":true,"api_error":"usage_limit_reached"}""")
        assertEquals(listOf("usage_limit_reached"), noText?.fields)
        assertEquals("usage_limit_reached", noText?.words)

        assertNull(ClaudeEngine.cliReport("""{"type":"assistant","message":{"content":[{"type":"text","text":"$quoted"}]}}"""))
        assertNull(
            ClaudeEngine.cliReport(
                """{"type":"user","message":{"content":[{"type":"tool_result","content":"if (balance < 0) error(\"$quoted\")"}]}}""",
            ),
        )
        assertNull(ClaudeEngine.cliReport("""{"type":"result","subtype":"success","is_error":false,"result":"Fixed: $quoted"}"""))
        assertNull(ClaudeEngine.cliReport("""{"type":"system","subtype":"hook_response","output":"$quoted"}"""))
        assertNull(ClaudeEngine.cliReport("   "))
    }

    /**
     * An allowlist, in the shapes Claude Code 2.1 prints: the descriptions and summaries of the agent's tasks, a hook's
     * summary, a rate-limit event and the commands a failed run was refused say whatever the agent wrote, and are never
     * read; a failed result is read for its own fields only; a JSON line cut short by a kill is nobody's word.
     */
    @Test
    fun `only the CLI's error reports are read, field by field, never what the agent wrote`() {
        val phrase = "You've hit your weekly limit: usage limit reached"
        val agents =
            listOf(
                """{"type":"system","subtype":"task_started","task_id":"t1","tool_use_id":"toolu_1",""" +
                    """"description":"Grep for '$phrase'","task_type":"local_bash","uuid":"u1","session_id":"s1"}""",
                """{"type":"system","subtype":"task_progress","task_id":"t1","description":"Check '$phrase' handling",""" +
                    """"usage":{"total_tokens":10},"uuid":"u2","session_id":"s1"}""",
                """{"type":"system","subtype":"task_notification","task_id":"t1","status":"completed","output_file":"/tmp/t1",""" +
                    """"summary":"$phrase found in 3 files","uuid":"u3","session_id":"s1"}""",
                """{"type":"system","subtype":"stop_hook_summary","hookCount":1,"hookErrors":["$phrase"],""" +
                    """"preventedContinuation":false,"uuid":"u4","session_id":"s1"}""",
                """{"type":"rate_limit_event","rate_limit_info":{"status":"allowed_warning","rateLimitType":"seven_day",""" +
                    """"resetsAt":1761451200},"uuid":"u5"}""",
                """{"type":"result","subtype":"error_max_turns","is_error":true,"num_turns":101,"permission_denials":[""" +
                    """{"tool_name":"Bash","tool_use_id":"toolu_2","tool_input":{"command":"echo '$phrase'"}}],"uuid":"u6"}""",
                """{"type":"result","subtype":"success","is_error":true,"result":"$phrase""",
            )
        agents.forEach { assertNull(ClaudeEngine.cliReport(it), it) }

        val maxTurns =
            ClaudeEngine.cliReport(
                """{"type":"result","subtype":"error_max_turns","is_error":true,""" +
                    """"errors":["Reached the maximum number of turns (100)"],""" +
                    """"permission_denials":[{"tool_name":"Write","tool_input":{"content":"$phrase"}}]}""",
            )
        assertEquals(listOf("Reached the maximum number of turns (100)"), maxTurns?.fields)
        val usageLimit =
            ClaudeEngine.cliReport(
                """{"type":"result","subtype":"success","is_error":true,"num_turns":1,""" +
                    """"result":"You've hit your weekly limit · resets 11am (UTC)","permission_denials":[],""" +
                    """"api_error_status":429,"api_error":"usage_limit_reached","uuid":"u7"}""",
            )
        assertEquals(listOf("You've hit your weekly limit · resets 11am (UTC)", "429", "usage_limit_reached"), usageLimit?.fields)
        assertEquals("You've hit your weekly limit · resets 11am (UTC)", usageLimit?.words)
    }
}
