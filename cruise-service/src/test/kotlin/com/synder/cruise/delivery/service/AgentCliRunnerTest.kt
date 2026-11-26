package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.engine.AuthMethod
import com.synder.cruise.delivery.engine.ClaudeEngine
import com.synder.cruise.delivery.engine.EngineChoice
import com.synder.cruise.delivery.engine.GeminiEngine
import com.synder.cruise.integration.CredentialResolver
import com.synder.cruise.integration.IntegrationKeys
import java.io.File
import java.time.Duration
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

class AgentCliRunnerTest {
    private val credentials = mock(CredentialResolver::class.java)
    private val runner = AgentCliRunner(credentials)

    /** Claude signs in through its project's environment: here, a token to recognise. */
    private val claude =
        EngineChoice(
            ClaudeEngine({ it["CLAUDE_CODE_OAUTH_TOKEN"] = "project-token" }) { "claude" },
            model = null,
            authMethod = AuthMethod.SUBSCRIPTION,
        )
    private val gemini = EngineChoice(GeminiEngine { "gemini" }, model = null, authMethod = AuthMethod.API_KEY)

    @TempDir lateinit var tmp: File

    @Test
    fun `run returns ok and captures output for a successful command`() {
        val result = runner.run(tmp, claude, listOf("sh", "-c", "echo hello"), Duration.ofSeconds(10))
        assertTrue(result.ok)
        assertEquals(0, result.exitCode)
        assertFalse(result.timedOut)
        assertTrue(result.output.contains("hello"))
    }

    @Test
    fun `run reports a non-zero exit code`() {
        val result = runner.run(tmp, claude, listOf("sh", "-c", "exit 3"), Duration.ofSeconds(10))
        assertFalse(result.ok)
        assertEquals(3, result.exitCode)
        assertFalse(result.timedOut)
    }

    @Test
    fun `run times out and kills a hanging process`() {
        val start = System.currentTimeMillis()
        val result = runner.run(tmp, claude, listOf("sh", "-c", "sleep 10"), Duration.ofMillis(200))
        val elapsed = System.currentTimeMillis() - start
        assertTrue(result.timedOut)
        assertFalse(result.ok)
        assertTrue(elapsed < 5000, "should return promptly after timeout, took ${elapsed}ms")
    }

    @Test
    fun `a Claude run signs in with its project's Claude credential`() {
        val result = runner.run(tmp, claude, listOf("sh", "-c", "printf %s \"\$CLAUDE_CODE_OAUTH_TOKEN\""), Duration.ofSeconds(10))

        assertTrue(result.ok)
        assertEquals("project-token", result.output)
    }

    /** Whichever engine runs gets its own sign-in and nobody else's: a Gemini run its API key, and no Claude token. */
    @Test
    fun `another engine's run signs in with that engine's key alone`() {
        `when`(credentials.resolveOrNull(IntegrationKeys.GEMINI_API_KEY)).thenReturn("gemini-key")

        val result =
            runner.run(tmp, gemini, listOf("sh", "-c", "printf '%s|%s' \"\$GEMINI_API_KEY\" \"\$CLAUDE_CODE_OAUTH_TOKEN\""), Duration.ofSeconds(10))

        assertTrue(result.ok)
        assertEquals("gemini-key|", result.output)
    }
}
