package com.synder.cruise.delivery.engine

import com.fasterxml.jackson.databind.ObjectMapper
import java.io.File
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * A chat's turn on Codex and on Gemini: their CLI's command — a session's, with every permission, since the sandbox's
 * read-only project is what holds the turn to reading — and how their output reads: the answer, a tool at work, a problem.
 */
class ChatTurnsTest {
    private val mapper = ObjectMapper()
    private val temp = File("/repos/.projects/acme/.tmp/run-1")

    @Test
    fun `Codex's turn is a session's command that keeps no session and leaves its last message in the run's directory`() {
        val turn = CodexEngine { "codex" }.chatTurn("the prompt", "model-c", listOf("/repos/web"), temp)

        assertThat(turn.command).containsExactly(
            "codex",
            "exec",
            "--model",
            "model-c",
            "--json",
            "--dangerously-bypass-approvals-and-sandbox",
            "--ephemeral",
            "--output-last-message",
            "/repos/.projects/acme/.tmp/run-1/chat-answer.md",
            "the prompt",
        )
        assertThat(turn.answer).isEqualTo(File(temp, "chat-answer.md"))
        assertThat(CodexEngine { "codex" }.chatTurn("p", null, emptyList(), temp).command).doesNotContain("--model")
    }

    @Test
    fun `Gemini's turn is a session's own command, with the repositories it reads besides`() {
        val engine = GeminiEngine { "gemini" }
        val turn = engine.chatTurn("the prompt", "model-d", listOf("/repos/web", "/repos/api"), temp)

        assertThat(turn.command).isEqualTo(engine.buildCommand("the prompt", "model-d", 0, listOf("/repos/web", "/repos/api")))
        assertThat(turn.command).contains("--skip-trust", "--yolo", "--include-directories", "/repos/web,/repos/api")
        assertThat(turn.answer).isNull()
    }

    /** What each keeps under HOME stays writable in a run that may change nothing else. */
    @Test
    fun `each engine names where its CLI keeps its own files, and Claude runs chats its own way`() {
        assertThat(CodexEngine { "codex" }.homeState).containsExactly(".codex")
        assertThat(GeminiEngine { "gemini" }.homeState).containsExactly(".gemini")
        val claude = ClaudeEngine({}) { "claude" }
        assertThat(claude.runsChats).isTrue()
        assertThat(claude.chatTurn("p", null, emptyList(), temp)).isNull()
        assertThat(listOf(CodexEngine { "codex" }.runsChats, GeminiEngine { "gemini" }.runsChats)).containsOnly(true)
    }

    @Test
    fun `Codex's events - its messages are the answer, a command is shown, an error is the problem`() {
        val output = CodexChat(mapper)

        assertThat(output.line("""{"type":"thread.started","thread_id":"0199a213-81c0-7800-8aa1-bbab2a035a53"}""")).isNull()
        assertThat(output.line("""{"type":"item.completed","item":{"id":"item_0","type":"reasoning","text":"**Scanning**"}}""")).isNull()
        assertThat(
            output.line(
                """{"type":"item.started","item":{"id":"item_1","type":"command_execution","command":"bash -lc 'rg refund'","status":"in_progress"}}""",
            ),
        ).isEqualTo(ChatLine(tool = "🔧 shell(bash -lc 'rg refund')"))
        assertThat(
            output.line(
                """{"type":"item.completed","item":{"id":"item_1","type":"command_execution","command":"bash -lc 'rg refund'","exit_code":0}}""",
            ),
        ).isNull()
        assertThat(
            output.line(
                """{"type":"item.completed","item":{"id":"item_2","type":"agent_message","text":"Refunds are netted in SettlementReport."}}""",
            ),
        ).isEqualTo(ChatLine(text = "Refunds are netted in SettlementReport.\n\n"))
        assertThat(output.line("""{"type":"turn.completed","usage":{"input_tokens":24763,"output_tokens":122}}""")).isNull()
        assertThat(output.line("""{"type":"error","message":"stream disconnected before completion"}"""))
            .isEqualTo(ChatLine(problem = "stream disconnected before completion"))
        assertThat(output.line("""{"type":"turn.failed","error":{"message":"You exceeded your current quota"}}"""))
            .isEqualTo(ChatLine(problem = "You exceeded your current quota"))
        assertThat(output.line("ERROR: 401 Unauthorized")).describedAs("the CLI's own words").isEqualTo(ChatLine(problem = "ERROR: 401 Unauthorized"))
        assertThat(output.line("   ")).isNull()
    }

    @Test
    fun `Gemini's events - the assistant's pieces are the answer as they come, a tool is shown, a failed run is the problem`() {
        val output = GeminiChat(mapper)

        assertThat(output.line("""{"type":"init","session_id":"s","model":"model-d"}""")).isNull()
        assertThat(output.line("""{"type":"message","role":"user","content":"the prompt"}""")).describedAs("the prompt echoed back").isNull()
        assertThat(
            output.line("""{"type":"message","role":"assistant","content":"Refunds are ","delta":true}"""),
        ).isEqualTo(ChatLine(text = "Refunds are "))
        assertThat(
            output.line("""{"type":"message","role":"assistant","content":"netted.\n","delta":true}"""),
        ).isEqualTo(ChatLine(text = "netted.\n"))
        assertThat(output.line("""{"type":"tool_use","tool_name":"read_file","tool_id":"t1","parameters":{"file_path":"src/Report.kt"}}"""))
            .isEqualTo(ChatLine(tool = "🔧 read_file(src/Report.kt)"))
        assertThat(output.line("""{"type":"tool_result","tool_id":"t1","status":"success","output":"…"}""")).isNull()
        assertThat(output.line("""{"type":"result","status":"success","stats":{}}""")).isNull()
        assertThat(output.line("""{"type":"result","status":"error","error":{"type":"FatalAuthenticationError","message":"API key not valid"}}"""))
            .isEqualTo(ChatLine(problem = "FatalAuthenticationError: API key not valid"))
        assertThat(output.line("Attempt 1 failed: You exceeded your current quota. Retrying after 24997ms..."))
            .isEqualTo(ChatLine(problem = "Attempt 1 failed: You exceeded your current quota. Retrying after 24997ms..."))
    }

    /** A turn with no reply because of a quota says so in the portal's words, once, before what Google said. */
    @Test
    fun `Gemini's quota is told to the chat with what it means, once a turn`() {
        val gemini = GeminiEngine(quota = { listOf(Regex("(?i)exceeded your current quota")) }) { "gemini" }
        val turn = gemini.chatTurn("hi", null, emptyList(), null)
        val refused = "Attempt 1 failed: You exceeded your current quota, please check your plan and billing details."

        val first = turn.output.line(refused)?.problem
        val second = turn.output.line(refused.replace("Attempt 1", "Attempt 2"))?.problem

        assertThat(first)
            .startsWith("Gemini's quota is reached: Google limits how much this key or account may use.")
            .contains("Organization settings → Connections → AI Engine API")
            .endsWith("Google said: $refused")
        assertThat(second).isEqualTo(refused.replace("Attempt 1", "Attempt 2"))
        assertThat(
            GeminiEngine { "gemini" }
                .chatTurn("hi", null, emptyList(), null)
                .output
                .line(refused)
                ?.problem,
        ).isEqualTo(refused)
    }

    /**
     * `codex exec` takes an API key from CODEX_API_KEY. With OPENAI_API_KEY alone it sent none — OpenAI answered "Missing
     * bearer or basic authentication in header" — so a session on Codex by an API key never signed in.
     */
    @Test
    fun `Codex is handed its key in the variable its CLI reads, and under the key's own name`() {
        val credentials = org.mockito.Mockito.mock(com.synder.cruise.integration.CredentialResolver::class.java)
        org.mockito.Mockito
            .`when`(credentials.resolveOrNull("OPENAI_API_KEY"))
            .thenReturn("the-key")
        val engine = CodexEngine { "codex" }

        val byKey = mutableMapOf<String, String>().also { engine.injectAuthEnv(it, credentials, AuthMethod.API_KEY) }
        val bySubscription = mutableMapOf<String, String>().also { engine.injectAuthEnv(it, credentials, AuthMethod.SUBSCRIPTION) }

        assertThat(byKey).containsExactlyInAnyOrderEntriesOf(mapOf("CODEX_API_KEY" to "the-key", "OPENAI_API_KEY" to "the-key"))
        assertThat(bySubscription).describedAs("a subscription is the CLI's own login: no key is handed").isEmpty()
    }

    /** A retry the CLI announces is not what went wrong; what ends the turn is. */
    @Test
    fun `Codex's announced retries are not the problem, the error that ends the turn is`() {
        val output = CodexChat(mapper)

        assertThat(
            output.line("""{"type":"error","message":"Reconnecting... 4/5 (unexpected status 401 Unauthorized: Incorrect API key provided)"}"""),
        ).isNull()
        assertThat(output.line("""{"type":"error","message":"unexpected status 401 Unauthorized: Incorrect API key provided"}"""))
            .isEqualTo(ChatLine(problem = "unexpected status 401 Unauthorized: Incorrect API key provided"))
        // A line of the CLI's own log loses its time: said again a second later, it is the same line.
        assertThat(
            output.line("2026-11-18T15:59:23.611055Z ERROR codex_api::endpoint::responses_websocket: failed to connect to Responses WebSocket"),
        ).isEqualTo(ChatLine(problem = "ERROR codex_api::endpoint::responses_websocket: failed to connect to Responses WebSocket"))
    }

    /**
     * What the Gemini CLI printed, live, for a key Google did not know: a stack trace and an error dumped as escaped JSON.
     * A chat is told the part a person can read.
     */
    @Test
    fun `a CLI's dumped error is told without its stack and its escapes, kept short`() {
        assertThat(
            chatProblem("    at async Turn.run (file:///usr/local/lib/node_modules/@google/gemini-cli/bundle/chunk-RZ3ZVTZB.js:335129:24) {"),
        ).isNull()
        assertThat(chatProblem("  },")).isNull()
        assertThat(chatProblem("   ")).isNull()
        val dumped =
            """unknown: [API Error: {"error":{"message":"{\\n  \\"error\\": {\\n    \\"code\\": 400,\\n    \\"message\\": \\"API key not valid. Please pass a valid API key.\\",\\n    \\"status\\": \\"INVALID_ARGUMENT\\""""

        assertThat(chatProblem(dumped))
            .isEqualTo(
                """unknown: [API Error: {"error":{"message":"{ "error": { "code": 400, "message": "API key not valid. Please pass a valid API key.", "status": "INVALID_ARGUMENT"""",
            )
        assertThat(chatProblem("x".repeat(1000))).hasSize(CHAT_PROBLEM_LENGTH)
        assertThat(
            GeminiChat(mapper).line("    at async main (file:///usr/local/lib/node_modules/@google/gemini-cli/bundle/gemini.js:21:5)"),
        ).isNull()
    }
}
