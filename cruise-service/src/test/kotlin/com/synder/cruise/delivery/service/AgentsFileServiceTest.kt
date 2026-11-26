package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.engine.AuthMethod
import com.synder.cruise.delivery.engine.ClaudeEngine
import com.synder.cruise.delivery.engine.EngineChoice
import com.synder.cruise.delivery.engine.GeminiEngine
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantContext
import java.io.File
import java.time.Duration
import java.time.Instant
import java.util.Collections
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.io.TempDir
import org.mockito.ArgumentMatchers
import org.mockito.Mock
import org.mockito.Mockito
import org.mockito.Mockito.`when`
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.quality.Strictness

@Suppress("UNCHECKED_CAST")
private fun <T> anyOf(clazz: Class<T>): T = ArgumentMatchers.any(clazz) as T

/**
 * A repository's AGENTS.md: written by whichever engine the project has connected, updated in place when the portal
 * generated it, shown and never written when the repository commits it.
 */
@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class AgentsFileServiceTest {
    @Mock lateinit var settings: DeliverySettingsResolver

    @Mock lateinit var engines: ConnectedEngines

    @Mock lateinit var runner: AgentCliRunner

    @Mock lateinit var git: GitExecutor

    @Mock lateinit var workspaces: SessionWorkspaceManager

    @TempDir lateinit var tmp: File
    private lateinit var agentsFileService: AgentsFileService

    private val gemini = EngineChoice(GeminiEngine { "gemini" }, model = "model-a", authMethod = AuthMethod.API_KEY)
    private val claude = EngineChoice(ClaudeEngine({}) { "claude" }, model = null, authMethod = AuthMethod.SUBSCRIPTION)

    /** The names git tracks in every clone of the test. */
    private val committed = mutableSetOf<String>()

    /** Every command the runner was handed, with the engine it was handed for. */
    private val ran = Collections.synchronizedList(mutableListOf<Pair<EngineChoice, List<String>>>())

    @BeforeEach
    fun setUp() {
        `when`(settings.getString(DeliverySettingKeys.REPOS_BASE_PATH, "/opt/repos")).thenReturn(tmp.absolutePath)
        `when`(settings.getInt(ArgumentMatchers.anyString(), ArgumentMatchers.anyInt())).thenReturn(100)
        `when`(engines.pick()).thenReturn(gemini)
        `when`(git.run(anyOf(File::class.java), ArgumentMatchers.anyList())).thenAnswer { call ->
            val args = call.getArgument<List<String>>(1)
            when (args.first()) {
                "ls-files" -> GitResult(true, 0, if (args.last() in committed) args.last() else "")
                "log" -> GitResult(true, 0, "2026-11-10T09:30:00+02:00\n")
                else -> GitResult(false, 1, "")
            }
        }
        agentsFileService = AgentsFileService(settings, engines, runner, git, workspaces)
    }

    /** The engine's run: [write] is what it leaves in the clone; it answers a clean exit. */
    private fun theRunWrites(write: (File) -> Unit) {
        `when`(runner.run(anyOf(File::class.java), anyOf(EngineChoice::class.java), ArgumentMatchers.anyList(), anyOf(Duration::class.java)))
            .thenAnswer { call ->
                ran += call.getArgument<EngineChoice>(1) to call.getArgument<List<String>>(2)
                write(call.getArgument(0))
                CliResult(ok = true, exitCode = 0, timedOut = false, output = "")
            }
    }

    private fun theRunEnds(result: CliResult) {
        `when`(runner.run(anyOf(File::class.java), anyOf(EngineChoice::class.java), ArgumentMatchers.anyList(), anyOf(Duration::class.java)))
            .thenReturn(result)
    }

    private fun clone(repo: String): File = File(tmp, repo).apply { mkdirs() }

    @Test
    fun `a clone with no guide has none, and one with an AGENTS_md says whose it is and when it changed`() {
        val repo = clone("repoA")
        assertFalse(agentsFileService.info("repoA").present)
        assertNull(agentsFileService.content("repoA"))

        File(repo, "AGENTS.md").apply { writeText("# hi") }.setLastModified(1_700_000_000_000)

        val info = agentsFileService.info("repoA")
        assertTrue(info.present)
        assertEquals("AGENTS.md", info.fileName)
        assertEquals("generated", info.source)
        assertEquals(Instant.ofEpochMilli(1_700_000_000_000).toString(), info.updatedAt)
        assertEquals("# hi", agentsFileService.content("repoA")?.content)
        assertEquals("generated", agentsFileService.content("repoA")?.source)
    }

    @Test
    fun `the project's connected engine writes the file, on Default's model, and the file stays out of every branch`() {
        clone("repoA")
        theRunWrites { File(it, "AGENTS.md").writeText("# generated") }

        assertEquals("Gemini", agentsFileService.start("repoA"))
        waitUntilIdle("repoA")

        val (engine, command) = ran.single()
        assertEquals(gemini, engine)
        assertEquals("gemini", command.first())
        assertEquals("model-a", command[command.indexOf("--model") + 1])
        assertTrue(command.last().startsWith("Analyze this repository and create a file named AGENTS.md"), command.last())
        val info = agentsFileService.info("repoA")
        assertTrue(info.present)
        assertFalse(info.generating)
        assertNull(info.engine)
        assertNull(info.error)
        Mockito.verify(workspaces).ignoreLocally("repoA", "AGENTS.md")
    }

    /** Claude is one engine among the others now: it writes the file where it is the one the project has connected. */
    @Test
    fun `where Claude is the connected engine, Claude writes it`() {
        clone("repoA")
        `when`(engines.pick()).thenReturn(claude)
        theRunWrites { File(it, "AGENTS.md").writeText("# generated") }

        assertEquals("Claude", agentsFileService.start("repoA"))
        waitUntilIdle("repoA")

        assertEquals("claude", ran.single().second.first())
        assertTrue(agentsFileService.info("repoA").present)
    }

    @Test
    fun `pressed again, it updates the generated file in place, and the time moves even when nothing needed correcting`() {
        val file = File(clone("repoA"), "AGENTS.md").apply { writeText("# generated") }
        file.setLastModified(1_700_000_000_000)
        theRunWrites { }

        agentsFileService.start("repoA")
        waitUntilIdle("repoA")

        val prompt = ran.single().second.last()
        assertTrue(prompt.contains("Bring it up to date with the"), prompt)
        assertFalse(prompt.contains("create a file named"), prompt)
        assertEquals("# generated", file.readText())
        assertTrue(Instant.parse(agentsFileService.info("repoA").updatedAt).isAfter(Instant.ofEpochMilli(1_700_000_000_000)))
    }

    @Test
    fun `a guide the repository commits is shown with its last commit, and never written`() {
        File(clone("repoA"), "CLAUDE.md").writeText("# the repository's own")
        committed += "CLAUDE.md"

        val info = agentsFileService.info("repoA")
        assertEquals("committed", info.source)
        assertEquals("CLAUDE.md", info.fileName)
        assertEquals("2026-11-10T07:30:00Z", info.updatedAt)
        val refused = assertThrows(IllegalStateException::class.java) { agentsFileService.start("repoA") }
        assertEquals("CLAUDE.md is committed in repoA: it is the repository's own — change it there", refused.message)
        assertFalse(agentsFileService.info("repoA").generating)
        Mockito.verifyNoInteractions(runner)
    }

    @Test
    fun `a project with no engine connected is refused with the reason, and nothing starts`() {
        clone("repoA")
        `when`(engines.pick()).thenThrow(LocalSessionRefused("No Claude subscription is set"))

        val refused = assertThrows(LocalSessionRefused::class.java) { agentsFileService.start("repoA") }

        assertEquals("No Claude subscription is set", refused.message)
        assertFalse(agentsFileService.info("repoA").generating)
        Mockito.verifyNoInteractions(runner)
    }

    @Test
    fun `a run that fails says which engine failed and how`() {
        clone("repoA")

        theRunEnds(CliResult(ok = false, exitCode = 2, timedOut = false, output = "boom"))
        agentsFileService.start("repoA")
        waitUntilIdle("repoA")
        assertEquals("Gemini exited 2: boom", agentsFileService.info("repoA").error)

        theRunEnds(CliResult(ok = false, exitCode = -1, timedOut = true, output = ""))
        agentsFileService.start("repoA")
        waitUntilIdle("repoA")
        assertEquals("Gemini timed out after 10 min", agentsFileService.info("repoA").error)

        theRunEnds(CliResult(ok = true, exitCode = 0, timedOut = false, output = ""))
        agentsFileService.start("repoA")
        waitUntilIdle("repoA")
        assertEquals("Gemini finished but AGENTS.md was not created", agentsFileService.info("repoA").error)
        assertFalse(agentsFileService.info("repoA").present)
    }

    @Test
    fun `while one is being written the panel says by which engine, and a second start is refused`() {
        clone("repoA")
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        `when`(runner.run(anyOf(File::class.java), anyOf(EngineChoice::class.java), ArgumentMatchers.anyList(), anyOf(Duration::class.java)))
            .thenAnswer {
                started.countDown()
                release.await()
                CliResult(ok = true, exitCode = 0, timedOut = false, output = "")
            }

        agentsFileService.start("repoA")
        assertTrue(started.await(2, TimeUnit.SECONDS))
        assertTrue(agentsFileService.info("repoA").generating)
        assertEquals("Gemini", agentsFileService.info("repoA").engine)
        assertEquals(
            "AGENTS.md generation already in progress for repoA",
            assertThrows(IllegalStateException::class.java) { agentsFileService.start("repoA") }.message,
        )
        release.countDown()
        waitUntilIdle("repoA")
    }

    /**
     * Two projects can both have a repository of the same name, each its own clone: a generation in one does not refuse the
     * other's, while a second in the same project still is. Each runs as its project, in its project's clone, and keeps
     * its own last error.
     */
    @Test
    fun `a repository of the same name in another project generates on its own, as that project`() {
        val acme = Tenant(UUID.randomUUID(), UUID.randomUUID(), "acme")
        val beta = Tenant(UUID.randomUUID(), UUID.randomUUID(), "beta")
        val roots = mapOf(acme to File(tmp, "acme"), beta to File(tmp, "beta"))
        `when`(settings.getString(DeliverySettingKeys.REPOS_BASE_PATH, "/opt/repos")).thenAnswer { roots.getValue(TenantContext.get()!!).path }
        roots.values.forEach { File(it, "repoA").mkdirs() }
        val release = CountDownLatch(1)
        val where = Collections.synchronizedList(mutableListOf<Pair<Tenant?, File>>())
        `when`(runner.run(anyOf(File::class.java), anyOf(EngineChoice::class.java), ArgumentMatchers.anyList(), anyOf(Duration::class.java)))
            .thenAnswer { inv ->
                val dir = inv.getArgument<File>(0)
                where += TenantContext.get() to dir
                release.await(5, TimeUnit.SECONDS)
                if (TenantContext.get() == acme) {
                    CliResult(ok = false, exitCode = 2, timedOut = false, output = "boom")
                } else {
                    File(dir, "AGENTS.md").writeText("# generated")
                    CliResult(ok = true, exitCode = 0, timedOut = false, output = "")
                }
            }

        TenantContext.run(acme) { agentsFileService.start("repoA") }
        assertThrows(IllegalStateException::class.java) { TenantContext.run(acme) { agentsFileService.start("repoA") } }
        TenantContext.run(beta) { agentsFileService.start("repoA") }
        assertTrue(TenantContext.run(beta) { agentsFileService.info("repoA").generating })
        release.countDown()
        roots.keys.forEach { tenant -> TenantContext.run(tenant) { waitUntilIdle("repoA") } }

        assertEquals(listOf(acme to File(roots.getValue(acme), "repoA"), beta to File(roots.getValue(beta), "repoA")), where.toList())
        assertTrue(TenantContext.run(acme) { agentsFileService.info("repoA").error }!!.contains("exited 2"))
        assertNull(TenantContext.run(beta) { agentsFileService.info("repoA").error })
    }

    private fun waitUntilIdle(repo: String) {
        val deadline = System.currentTimeMillis() + 5000
        while (agentsFileService.info(repo).generating && System.currentTimeMillis() < deadline) {
            Thread.sleep(20)
        }
        assertFalse(agentsFileService.info(repo).generating, "generation did not finish in time")
    }
}
