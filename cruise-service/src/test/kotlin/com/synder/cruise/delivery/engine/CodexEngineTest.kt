package com.synder.cruise.delivery.engine

import com.synder.cruise.integration.CredentialResolver
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mockito.Mockito

class CodexEngineTest {
    private val engine = CodexEngine { "codex" }

    @Test
    fun `buildCommand uses exec + json + model + prompt`() {
        val cmd = engine.buildCommand("fix it", model = "gpt-5.3-codex", maxTurns = 100)
        assertEquals(listOf("codex", "exec"), cmd.take(2))
        assertTrue("--json" in cmd)
        assertEquals("gpt-5.3-codex", cmd[cmd.indexOf("--model") + 1])
        assertEquals("fix it", cmd.last()) // prompt is positional
    }

    @Test
    fun `API_KEY injects OPENAI_API_KEY`() {
        val creds = Mockito.mock(CredentialResolver::class.java)
        Mockito.`when`(creds.resolveOrNull("OPENAI_API_KEY")).thenReturn("sk-x")
        val env = mutableMapOf<String, String>()
        engine.injectAuthEnv(env, creds, AuthMethod.API_KEY)
        assertEquals("sk-x", env["OPENAI_API_KEY"])
    }

    @Test
    fun `SUBSCRIPTION injects nothing`() {
        val creds = Mockito.mock(CredentialResolver::class.java)
        val env = mutableMapOf<String, String>()
        engine.injectAuthEnv(env, creds, AuthMethod.SUBSCRIPTION)
        assertNull(env["OPENAI_API_KEY"])
    }

    /** Codex runs without a sandbox: it reads the snapshot where it is, with the command it always had. */
    @Test
    fun `a session that reads a snapshot runs the same command`() {
        org.junit.jupiter.api.Assertions.assertEquals(
            engine.buildCommand("fix it", "gpt-5.5", 100),
            engine.buildCommand("fix it", "gpt-5.5", 100, listOf("/opt/repos/.sources/ACME-1/snap-2")),
        )
    }

    /** A hand-over's answer is the agent's last message: each message it finishes is given whole, and nothing else is. */
    @Test
    fun `the agent's finished message is the run's answer, and no other event is`() {
        val message = """{"type":"item.completed","item":{"id":"i1","type":"agent_message","text":"{\"whatToTest\":[]}"}}"""

        assertEquals("""{"whatToTest":[]}""", engine.resultText(message))
        assertEquals("""{"whatToTest":[]}""", engine.answerReader().line(message))
        assertNull(engine.resultText("""{"type":"item.started","item":{"type":"agent_message","text":"half"}}"""))
        assertNull(engine.resultText("""{"type":"item.completed","item":{"type":"command_execution","command":"cat a","exit_code":0}}"""))
        assertNull(engine.resultText("""{"type":"turn.completed","usage":{}}"""))
        assertNull(engine.resultText("Reconnecting... 1/5"))
        assertNull(engine.resultText(""))
        assertTrue(engine.readOnlyBySandbox)
    }
}
