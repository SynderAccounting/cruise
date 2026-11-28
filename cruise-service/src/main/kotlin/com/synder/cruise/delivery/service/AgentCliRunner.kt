package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.engine.EngineChoice
import com.synder.cruise.delivery.process.AgentProcessLauncher
import com.synder.cruise.delivery.process.AgentRun
import com.synder.cruise.delivery.process.AgentRuns
import com.synder.cruise.integration.CredentialResolver
import com.synder.cruise.shared.process.ChildProcesses
import com.synder.cruise.shared.process.ProcessTree
import java.io.File
import java.time.Duration
import java.util.concurrent.TimeUnit
import org.springframework.stereotype.Component

/**
 * Runs a one-off command of an agent CLI — whichever engine's — in a working directory, bounded by a timeout. Combined
 * stdout+stderr is redirected to a temp file (not a pipe), so a hung process is governed by the
 * timeout instead of blocking a reader thread forever. The portal's environment minus its secrets
 * ([ChildProcesses]) is inherited — PATH and HOME — and the engine's own sign-in is added as a session's is
 * ([com.synder.cruise.delivery.engine.AgentEngine.injectAuthEnv]): Claude's project credential and config directory, or
 * Codex's or Gemini's API key. It mirrors the process launch in AgentSessionManager, the project's home and temporary
 * directory ([AgentRuns]) and [oomSacrificialCommand] included: no CLI the portal spawns outranks the portal itself when
 * the kernel goes looking for memory to reclaim.
 */
@Component
class AgentCliRunner(
    private val credentials: CredentialResolver,
    /** The project's home, caches and temporary directory the run gets ([AgentRuns]). */
    private val runs: AgentRuns = AgentRuns.UNCONFINED,
) {
    fun run(
        workingDir: File,
        choice: EngineChoice,
        command: List<String>,
        timeout: Duration,
    ): CliResult {
        val outFile = File.createTempFile("agent-cli-", ".log")
        var run: AgentRun? = null
        try {
            val pb =
                ChildProcesses
                    .builder(command)
                    .directory(workingDir)
                    .redirectErrorStream(true)
                    .redirectOutput(outFile)
            val opened = runs.open(pb.environment()).also { run = it }
            choice.engine.injectAuthEnv(pb.environment(), credentials, choice.authMethod)
            pb.command(opened.command(command, pb.environment(), workingDir))
            val process = AgentProcessLauncher.start(pb)
            val finished = process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)
            if (!finished) {
                // The run uses tools — git, a build — whose processes go with it.
                ProcessTree.kill(process)
                process.waitFor(10, TimeUnit.SECONDS)
                return CliResult(ok = false, exitCode = -1, timedOut = true, output = tail(outFile))
            }
            val exit = process.exitValue()
            return CliResult(ok = exit == 0, exitCode = exit, timedOut = false, output = tail(outFile))
        } finally {
            run?.close()
            outFile.delete()
        }
    }

    private fun tail(file: File): String {
        if (!file.exists()) return ""
        val text = file.readText()
        return if (text.length <= MAX_OUTPUT) text else text.takeLast(MAX_OUTPUT)
    }

    private companion object {
        const val MAX_OUTPUT = 2000
    }
}
