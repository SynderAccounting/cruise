package com.synder.cruise.delivery.engine

import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.integration.CredentialResolver
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mockito.Mockito

class GeminiEngineTest {
    private val engine = GeminiEngine { "gemini" }

    @Test
    fun `buildCommand uses model + yolo + stream-json + prompt`() {
        val cmd = engine.buildCommand("do x", model = "gemini-2.5-pro", maxTurns = 100)
        assertEquals("gemini", cmd.first())
        assertTrue("--yolo" in cmd)
        assertEquals("gemini-2.5-pro", cmd[cmd.indexOf("--model") + 1])
        assertEquals("stream-json", cmd[cmd.indexOf("--output-format") + 1])
        assertEquals("do x", cmd[cmd.indexOf("-p") + 1])
    }

    /**
     * Since its release 0.39.1 the CLI trusts no folder by itself in a run without a terminal: it drops `--yolo` and ends
     * with exit code 55, "Gemini CLI is not running in a trusted directory". Seen in production on 2026-11-17.
     */
    @Test
    fun `a session trusts its folder, or the CLI refuses to run in it`() {
        val cmd = engine.buildCommand("do x", model = null, maxTurns = 100)

        assertTrue("--skip-trust" in cmd)
        assertTrue(cmd.indexOf("--skip-trust") < cmd.indexOf("-p"), "an option, not part of the prompt")
        assertTrue("--skip-trust" in engine.buildCommand("do x", null, 100, readDirs = listOf("/a")))
    }

    @Test
    fun `the agent's text is logged line by line, however the stream cut it`() {
        val log = engine.outputFormat()

        assertEquals("", log.line(assistant("I will read the bu")))
        assertEquals("[Gemini] I will read the build file first.", log.line(assistant("ild file first.\nThen the te")))
        assertEquals("", log.line(assistant("sts")))
        assertEquals(
            "[Gemini] Then the tests\n→ read_file(/repo/build.gradle)",
            log.line(
                """{"type":"tool_use","timestamp":"t","tool_name":"read_file","tool_id":"1","parameters":{"absolute_path":"/repo/build.gradle"}}""",
            ),
        )
        assertEquals("", log.end())
    }

    @Test
    fun `text the run never finished is logged when its output ends`() {
        val log = engine.outputFormat()

        assertEquals("", log.line(assistant("Half a sen")))
        assertEquals("[Gemini] Half a sen", log.end())
        assertEquals("", log.end())
    }

    @Test
    fun `the prompt's echo, a tool's output and blank pieces are left out`() {
        val log = engine.outputFormat()

        assertEquals("", log.line("""{"type":"message","timestamp":"t","role":"user","content":"the whole prompt"}"""))
        assertEquals("", log.line("""{"type":"tool_result","timestamp":"t","tool_id":"1","status":"success","output":"1,400 lines of a file"}"""))
        assertEquals("", log.line(assistant("\n\n")))
        assertEquals("", log.line(""))
        assertEquals("", log.end())
    }

    @Test
    fun `the run's start, a failed tool, the CLI's own words and the end are named`() {
        val log = engine.outputFormat()

        assertEquals(
            "[session started] model: gemini-3.8-flash",
            log.line("""{"type":"init","timestamp":"t","session_id":"s","model":"gemini-3.8-flash"}"""),
        )
        assertEquals(
            "✗ tool failed: no such file",
            log.line(
                """{"type":"tool_result","timestamp":"t","tool_id":"2","status":"error","output":"x","error":{"type":"NOT_FOUND","message":"no such file"}}""",
            ),
        )
        assertEquals(
            "[Gemini warning] Loop detected",
            log.line("""{"type":"error","timestamp":"t","severity":"warning","message":"Loop detected"}"""),
        )
        assertEquals("[Result: success]", log.line("""{"type":"result","timestamp":"t","status":"success","stats":{"total_tokens":10}}"""))
        assertEquals(
            "[Result: error] FatalTurnLimitedError: Maximum session turns exceeded",
            log.line(
                """{"type":"result","timestamp":"t","status":"error","error":{"type":"FatalTurnLimitedError","message":"Maximum session turns exceeded"}}""",
            ),
        )
    }

    @Test
    fun `a line that is no event - the CLI's own words - is logged as it is, after the text before it`() {
        val log = engine.outputFormat()

        assertEquals("", log.line(assistant("Working")))
        assertEquals(
            "[Gemini] Working\nYOLO mode is enabled. All tool calls will be automatically approved.",
            log.line("YOLO mode is enabled. All tool calls will be automatically approved."),
        )
        assertEquals("[1, 2]", log.line("[1, 2]"))
    }

    /** The lines Google's API answered with on 2026-11-18, as the CLI printed them into a session's log. */
    private val refused =
        "Attempt 1 failed: You exceeded your current quota, please check your plan and billing details. For more information on this error, " +
            "head to: https://aistudio.google.com/docs/rate-limits."
    private val metric =
        "Quota exceeded for metric: generativelanguage.googleapis.com/generate_content_free_tier_input_token_count, limit: 250000, " +
            "model: gemini-3.5-flash-lite. Please retry in 24.997629594s"

    private val watching =
        GeminiEngine(quota = { listOf(Regex("(?i)exceeded your current quota"), Regex("(?i)quota exceeded for metric")) }) { "gemini" }

    @Test
    fun `a quota Google refused a call for is explained once, and the CLI's own lines stay`() {
        val log = watching.outputFormat()

        assertEquals("$refused\n${GeminiQuotaPatterns.SAID_IN_LOG}", log.line(refused))
        assertEquals(metric, log.line(metric), "said once: the CLI keeps retrying")
        assertEquals(refused.replace("Attempt 1", "Attempt 2"), log.line(refused.replace("Attempt 1", "Attempt 2")))
    }

    @Test
    fun `a run that got past its quota is not said to have stopped on it`() {
        val log = watching.outputFormat()
        log.line(refused)

        assertEquals("", log.line(assistant("Back to work")))
        assertEquals("[Gemini] Back to work\n[Result: success]", log.line("""{"type":"result","timestamp":"t","status":"success"}"""))
        assertEquals("", log.end())
    }

    @Test
    fun `a run that failed with the quota the last thing its CLI reported is said to have stopped on it`() {
        val log = watching.outputFormat()
        log.line(refused)

        assertEquals(
            "[Result: error] Error: gave up\n${GeminiQuotaPatterns.STOPPED_ON_IT}",
            log.line("""{"type":"result","timestamp":"t","status":"error","error":{"type":"Error","message":"gave up"}}"""),
        )
        assertEquals("", log.end(), "said once")
    }

    @Test
    fun `a run whose output ends on the quota with no result is said to have stopped on it`() {
        val log = watching.outputFormat()
        log.line(assistant("Reading the code"))
        log.line("""{"type":"error","timestamp":"t","severity":"error","message":"You exceeded your current quota"}""")

        assertEquals(GeminiQuotaPatterns.STOPPED_ON_IT, log.end())
    }

    @Test
    fun `with no pattern set no line is taken for a quota's`() {
        val log = engine.outputFormat()

        assertEquals(refused, log.line(refused))
        assertEquals("", log.end())
    }

    /** A hand-over's answer: what the assistant said since its last tool call, whole, once the run ended well. */
    @Test
    fun `a run's answer is the assistant's text since its last tool call, given when the run ends well`() {
        val answers = engine.answerReader()

        assertEquals(null, answers.line(assistant("I will read the change.")))
        assertEquals(null, answers.line("""{"type":"tool_use","timestamp":"t","tool_name":"run_shell_command","parameters":{"command":"cat a"}}"""))
        assertEquals(null, answers.line(assistant("""{"whatToTest":""")))
        assertEquals(null, answers.line("YOLO mode is enabled."))
        assertEquals(null, answers.line(assistant("""["the form"]}""" + "\n")))
        assertEquals("""{"whatToTest":["the form"]}""", answers.line("""{"type":"result","timestamp":"t","status":"success"}"""))
        assertTrue(engine.readOnlyBySandbox)
    }

    /** One more tool call after its last words — a file it looks at again — does not lose the answer it already gave. */
    @Test
    fun `a tool called after the assistant's last words leaves those words the answer`() {
        val answers = engine.answerReader()
        answers.line(assistant("Reading."))
        answers.line("""{"type":"tool_use","timestamp":"t","tool_name":"read_file","parameters":{"path":"a"}}""")
        answers.line(assistant("""{"whatToTest":[]}"""))
        answers.line("""{"type":"tool_use","timestamp":"t","tool_name":"read_file","parameters":{"path":"b"}}""")

        assertEquals("""{"whatToTest":[]}""", answers.line("""{"type":"result","timestamp":"t","status":"success"}"""))
    }

    @Test
    fun `a run that failed, or said nothing, has no answer`() {
        val failed = engine.answerReader()
        failed.line(assistant("Half an answer"))

        assertEquals(null, failed.line("""{"type":"result","timestamp":"t","status":"error","error":{"type":"Error","message":"gave up"}}"""))
        assertEquals(null, engine.answerReader().line("""{"type":"result","timestamp":"t","status":"success"}"""))
    }

    @Test
    fun `one event by itself reads as its own line`() {
        assertEquals("[Gemini] hello", engine.formatOutputLine(assistant("hello")))
        assertEquals("plain log", engine.formatOutputLine("plain log"))
        assertEquals("final answer", engine.formatOutputLine("""{"response":"final answer","stats":{}}"""))
    }

    private fun assistant(text: String): String =
        ObjectMapper().writeValueAsString(
            mapOf("type" to "message", "timestamp" to "t", "role" to "assistant", "content" to text, "delta" to true),
        )

    @Test
    fun `API_KEY injects GEMINI_API_KEY`() {
        val creds = Mockito.mock(CredentialResolver::class.java)
        Mockito.`when`(creds.resolveOrNull("GEMINI_API_KEY")).thenReturn("g-x")
        val env = mutableMapOf<String, String>()
        engine.injectAuthEnv(env, creds, AuthMethod.API_KEY)
        assertEquals("g-x", env["GEMINI_API_KEY"])
    }

    @Test
    fun `a session that reads a snapshot has it in its workspace`() {
        val cmd = engine.buildCommand("do x", model = null, maxTurns = 100, readDirs = listOf("/a", "/b"))

        org.junit.jupiter.api.Assertions
            .assertEquals("/a,/b", cmd[cmd.indexOf("--include-directories") + 1])
        org.junit.jupiter.api.Assertions
            .assertTrue("--include-directories" !in engine.buildCommand("do x", null, 100))
    }
}
