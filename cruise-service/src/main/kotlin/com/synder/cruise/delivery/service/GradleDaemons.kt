package com.synder.cruise.delivery.service

import com.synder.cruise.shared.files.AgentFiles
import jakarta.annotation.PreDestroy
import java.io.File
import java.time.Duration
import java.util.concurrent.Executors
import java.util.concurrent.Future
import mu.KotlinLogging
import org.springframework.stereotype.Component

private val logger = KotlinLogging.logger {}

/**
 * Stops the Gradle daemons of a project's managed Gradle home ([AgentBuildEnvironment]) once a stopped session leaves
 * none of the project's sessions running; best effort, and logged.
 *
 * A daemon is not in the tree of the session that started it (`./gradlew` starts it and exits; it is re-parented, in the
 * container to the portal's JVM, PID 1), and later builds reuse it. Killing the session's process tree
 * ([com.synder.cruise.shared.process.ProcessTree]) therefore leaves the daemon and its forked test JVMs building on.
 * So `gradle --stop` runs for every distribution the home holds (`wrapper/dists/…/bin/gradle`, each stopping its own
 * version's daemons) with the sessions' own `GRADLE_USER_HOME`, so only that home's daemons go. The worktree may be gone
 * by then and is not needed. The sandbox's PID namespace takes the daemon down with the session and closes this fully.
 *
 * Runs on a thread of its own so a Stop answers at once; [stillIdle] is asked again right before, so a session of the
 * project started meanwhile keeps its daemon. Each `--stop` is held to [timeout].
 */
@Component
class GradleDaemons {
    private val worker = Executors.newSingleThreadExecutor { work -> Thread(work, "gradle-daemon-stop").apply { isDaemon = true } }

    internal var timeout: Duration = TIMEOUT

    fun stopLater(
        gradleHome: File,
        why: String,
        stillIdle: () -> Boolean,
    ): Future<*> =
        worker.submit {
            if (!stillIdle()) {
                logger.info { "Gradle daemons of $gradleHome left running: another session of the project started meanwhile" }
                return@submit
            }
            stop(gradleHome, why)
        }

    /** Runs `gradle --stop` of every distribution in [gradleHome]; never throws. */
    internal fun stop(
        gradleHome: File,
        why: String,
    ) {
        val launchers = launchersIn(gradleHome)
        if (launchers.isEmpty()) {
            logger.info { "No Gradle distribution in $gradleHome: no daemon to stop ($why)" }
            return
        }
        for (gradle in launchers) {
            try {
                val run =
                    runBounded(
                        listOf(gradle.absolutePath, "--stop"),
                        gradleHome,
                        timeout,
                        environment = mapOf("GRADLE_USER_HOME" to gradleHome.absolutePath),
                        closeInput = true,
                    )
                val said =
                    run.output
                        .trim()
                        .lines()
                        .lastOrNull()
                        .orEmpty()
                        .take(MAX_SAID)
                if (run.exitCode == 0) {
                    logger.info { "Stopped the Gradle daemons of $gradleHome with $gradle ($why): $said" }
                } else {
                    logger.warn { "gradle --stop in $gradleHome ended with ${run.exitCode}${if (run.timedOut) " (timed out)" else ""}: $said" }
                }
            } catch (e: Exception) {
                logger.warn { "Could not run $gradle --stop for $gradleHome: ${e.message}" }
            }
        }
    }

    /** The executable `bin/gradle` of each downloaded distribution; no link in the home is followed to a launcher elsewhere. */
    private fun launchersIn(gradleHome: File): List<File> =
        AgentFiles
            .list(File(gradleHome, DISTS), gradleHome)
            .filter(AgentFiles::isDirectory)
            .flatMap { AgentFiles.list(it, gradleHome).filter(AgentFiles::isDirectory) }
            .flatMap { AgentFiles.list(it, gradleHome).filter(AgentFiles::isDirectory) }
            .map { File(it, "bin/gradle") }
            .filter { AgentFiles.isFile(it, gradleHome) && it.canExecute() }
            .sortedBy { it.path }

    @PreDestroy
    fun shutDown() {
        worker.shutdownNow()
    }

    companion object {
        /** Where a Gradle home keeps what the wrappers downloaded: `dists/<distribution>/<hash>/<gradle-x.y>`. */
        const val DISTS = "wrapper/dists"

        val TIMEOUT: Duration = Duration.ofSeconds(30)

        private const val MAX_SAID = 300
    }
}
