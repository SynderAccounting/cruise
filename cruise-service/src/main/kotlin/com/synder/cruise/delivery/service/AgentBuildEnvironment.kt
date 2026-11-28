package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.shared.files.AgentFiles
import java.io.File
import mu.KotlinLogging
import org.springframework.stereotype.Component

private val logger = KotlinLogging.logger {}

/**
 * Caps the builds an agent session runs. A session's build shares the portal's memory cgroup with the portal and other
 * sessions, while a repository sizes its JVMs for a laptop (core asks for `-Xmx8192m`, a 6g Groovy compiler fork, 4g
 * CodeNarc); a JVM that outgrows the server is killed by the kernel instead of failing with a message.
 *
 * Two files in `$GRADLE_USER_HOME` carry the limits, the only place Gradle reads in preference to a project's own
 * settings; the session is pointed at that directory explicitly so it never depends on HOME:
 * - `gradle.properties`: the daemon's `org.gradle.jvmargs` ([DeliverySettingKeys.AGENT_GRADLE_JVM_ARGS]).
 * - `init.d/cruise-agent-build-limits.gradle`: every forked JVM held to [DeliverySettingKeys.AGENT_GRADLE_FORK_MAX_HEAP],
 *   and CodeNarc checking without compiling first, in [DeliverySettingKeys.AGENT_CODENARC_HEAP]. A limit only lowers.
 *
 * Both are rewritten before every session, so a wiped volume or a hand edit cannot leave a build uncapped. A setting's
 * `off` removes its file, since the session builds in the same Gradle home and would keep reading a file nobody rewrites.
 */
@Component
class AgentBuildEnvironment(
    private val settingsResolver: DeliverySettingsResolver,
) {
    /**
     * Writes (or removes) the managed files and points [env] at the project's Gradle home, always, so a project's caches
     * and daemons stay in its own directory. Never throws: a session that refuses to start is worse than an uncapped
     * build. Returns the Gradle home, whose daemons a stopped session leaves behind ([GradleDaemons]).
     */
    fun apply(env: MutableMap<String, String>): File {
        val base = settingsResolver.getString(DeliverySettingKeys.REPOS_BASE_PATH, "/opt/repos")
        val gradleHome = File(base, GRADLE_HOME_DIR)
        env["GRADLE_USER_HOME"] = gradleHome.absolutePath
        try {
            val jvmArgs = settingsResolver.getString(DeliverySettingKeys.AGENT_GRADLE_JVM_ARGS, DEFAULT_GRADLE_JVM_ARGS).trim()
            val forkMaxHeap = heapSetting(DeliverySettingKeys.AGENT_GRADLE_FORK_MAX_HEAP, DEFAULT_FORK_MAX_HEAP)
            val codenarcHeap = heapSetting(DeliverySettingKeys.AGENT_CODENARC_HEAP, DEFAULT_CODENARC_HEAP)
            val capsDaemon = !jvmArgs.equals(OFF, ignoreCase = true)
            val capsForks = forkMaxHeap != null || codenarcHeap != null
            // The Gradle home is the project's, which sessions write in: no file of it is written or deleted through a link.
            val project = File(base)
            File(gradleHome, PROPERTIES_FILE).let {
                if (capsDaemon) AgentFiles.writeText(it, project, managedProperties(jvmArgs)) else AgentFiles.deleteTree(it, project)
            }
            File(gradleHome, INIT_SCRIPT).let {
                if (capsForks) AgentFiles.writeText(it, project, managedInitScript(forkMaxHeap, codenarcHeap)) else AgentFiles.deleteTree(it, project)
            }
        } catch (e: Exception) {
            logger.warn { "Could not write the agent build limits to $gradleHome — builds run on their repo's own settings: ${e.message}" }
        }
        return gradleHome
    }

    /** A heap size (`4g`, `3584m`), null for `off`, else [default]: the value is written into a Groovy script, so only a size may reach it. */
    private fun heapSetting(
        key: String,
        default: String,
    ): String? {
        val value = settingsResolver.getString(key, default).trim()
        return when {
            value.equals(OFF, ignoreCase = true) -> null
            HEAP_SIZE.matches(value) -> value
            else -> {
                logger.warn { "'$key' is not a heap size like 4g or 3584m: '$value' — using $default" }
                default
            }
        }
    }

    private fun managedProperties(jvmArgs: String): String =
        """
        # Managed by cruise-portal — rewritten before every agent session. To change the cap, edit
        # '${DeliverySettingKeys.AGENT_GRADLE_JVM_ARGS}' in Settings; edits made here do not survive.
        #
        # A session's build shares the portal's memory cgroup, so heap a repository sized for a laptop
        # gets the portal killed instead of the build. GRADLE_USER_HOME wins over a project's own
        # gradle.properties, which is exactly why the cap lives here. Single-threaded for the same
        # reason: every extra worker is another JVM in the same cgroup.
        org.gradle.jvmargs=$jvmArgs
        org.gradle.parallel=false
        org.gradle.workers.max=1
        # A daemon left idle after a phase keeps its whole heap resident until it expires, and the
        # default is three hours. Ten minutes is still long enough for the next build to reuse it.
        org.gradle.daemon.idletimeout=600000
        """.trimIndent() + "\n"

    /**
     * The init script, applied to every build after projects are evaluated, so the limit lands last. It adds no task
     * action (configuration-cache safe) and leaves a task it cannot handle alone with a note. Free of `$` so the Kotlin
     * template stays literal.
     */
    private fun managedInitScript(
        forkMaxHeap: String?,
        codenarcHeap: String?,
    ): String =
        """
        // Managed by cruise-portal — rewritten before every agent session. To change these limits, edit
        // '${DeliverySettingKeys.AGENT_GRADLE_FORK_MAX_HEAP}' and '${DeliverySettingKeys.AGENT_CODENARC_HEAP}' in Settings;
        // edits made here do not survive.
        //
        // Every JVM a build forks (the Groovy and Java compilers, tests, exec, CodeNarc) runs in the portal's memory
        // cgroup, beside the portal and the other sessions, while a repository sizes those JVMs for a laptop: core's
        // compiler asks for 6g, its CodeNarc for 4g and a full compile first. Here they are held to what the server
        // can give. A limit only lowers what a repository asks for; a JVM it does not size is left alone.

        def forkMaxHeap = ${groovyLiteral(forkMaxHeap)}
        def codenarcHeap = ${groovyLiteral(codenarcHeap)}

        def megabytes = { size ->
            def text = size == null ? '' : size.toString().trim().toLowerCase()
            if (!(text ==~ /\d+[kmgt]?/)) return null
            long n = text.replaceAll(/[kmgt]/, '') as long
            switch (text[-1]) {
                case 'k': return n.intdiv(1024)
                case 'm': return n
                case 'g': return n * 1024
                case 't': return n * 1024 * 1024
                default: return n.intdiv(1024 * 1024)
            }
        }
        // The lower of what a repository asks for and the limit; what it asks for when that is not a size.
        def lowered = { declared, String limit ->
            def asked = megabytes(declared)
            (asked != null && asked > megabytes(limit)) ? limit : declared
        }
        def read = { value -> value instanceof org.gradle.api.provider.Provider ? value.getOrNull() : value }
        def assign = { target, String name, value ->
            def current = target[name]
            if (current instanceof org.gradle.api.provider.Property || current instanceof org.gradle.api.provider.ListProperty) {
                current.set(value)
            } else {
                target[name] = value
            }
        }
        def note = { String path, String text -> println('cruise-portal: ' + path + ' ' + text) }
        def capSize = { String path, target, String name, String limit ->
            def declared = read(target[name])
            def capped = lowered(declared, limit)
            if (capped != declared) {
                assign(target, name, capped)
                note(path, 'heap ' + declared + ' -> ' + capped + ' (the server limit)')
            }
        }
        def capXmx = { String path, target, String name, String limit ->
            def declared = (read(target[name]) ?: []).collect { it.toString() }
            def capped = declared.collect { arg -> arg.startsWith('-Xmx') ? '-Xmx' + lowered(arg.substring(4), limit) : arg }
            if (capped != declared) {
                assign(target, name, capped)
                note(path, 'heap ' + declared.find { it.startsWith('-Xmx') } + ' -> ' + capped.find { it.startsWith('-Xmx') } + ' (the server limit)')
            }
        }
        def guarded = { String path, Closure work ->
            try {
                work()
            } catch (Throwable e) {
                note(path, 'keeps its own settings: ' + e.message)
            }
        }

        gradle.projectsEvaluated { g ->
            g.rootProject.allprojects { p ->
                if (forkMaxHeap) {
                    p.tasks.withType(org.gradle.api.tasks.compile.GroovyCompile).configureEach { t ->
                        guarded(t.path) {
                            capSize(t.path, t.groovyOptions.forkOptions, 'memoryMaximumSize', forkMaxHeap)
                            capXmx(t.path, t.groovyOptions.forkOptions, 'jvmArgs', forkMaxHeap)
                            capSize(t.path, t.options.forkOptions, 'memoryMaximumSize', forkMaxHeap)
                            capXmx(t.path, t.options.forkOptions, 'jvmArgs', forkMaxHeap)
                        }
                    }
                    p.tasks.withType(org.gradle.api.tasks.compile.JavaCompile).configureEach { t ->
                        guarded(t.path) {
                            capSize(t.path, t.options.forkOptions, 'memoryMaximumSize', forkMaxHeap)
                            capXmx(t.path, t.options.forkOptions, 'jvmArgs', forkMaxHeap)
                        }
                    }
                    [org.gradle.api.tasks.testing.Test, org.gradle.api.tasks.JavaExec].each { type ->
                        p.tasks.withType(type).configureEach { t ->
                            guarded(t.path) {
                                capSize(t.path, t, 'maxHeapSize', forkMaxHeap)
                                capXmx(t.path, t, 'jvmArgs', forkMaxHeap)
                            }
                        }
                    }
                }
                def codenarcLimit = codenarcHeap ?: forkMaxHeap
                if (codenarcLimit) {
                    p.tasks.withType(org.gradle.api.plugins.quality.CodeNarc).configureEach { t ->
                        guarded(t.path) {
                            if (codenarcHeap) {
                                // Replaced, not cleared: the collection a repository set may be shared with other tasks.
                                // Only a Gradle without the setter gets its own, task-owned collection emptied.
                                try {
                                    t.compilationClasspath = p.files()
                                } catch (Throwable ignored) {
                                    t.compilationClasspath.setFrom()
                                }
                                note(t.path, 'checks the sources without compiling them first')
                            }
                            capSize(t.path, t, 'maxHeapSize', codenarcLimit)
                        }
                    }
                }
            }
        }
        """.trimIndent() + "\n"

    private fun groovyLiteral(size: String?): String = size?.let { "'$it'" } ?: "null"

    companion object {
        /** The daemon's own heap (forked JVMs do the heavy work). Keep `-Dfile.encoding=UTF-8` in a replacement: it REPLACES the repository's line. */
        const val DEFAULT_GRADLE_JVM_ARGS = "-Dfile.encoding=UTF-8 -Xmx1024m -XX:MaxMetaspaceSize=384m"

        /** What core's main compile needs (3g ran out, 4g passes) and what fits beside the portal on the 8 GB box. */
        const val DEFAULT_FORK_MAX_HEAP = "4g"

        const val DEFAULT_CODENARC_HEAP = "2g"

        const val OFF = "off"

        const val GRADLE_HOME_DIR = ".gradle"

        const val PROPERTIES_FILE = "gradle.properties"

        const val INIT_SCRIPT = "init.d/cruise-agent-build-limits.gradle"

        private val HEAP_SIZE = Regex("""\d+[mMgG]""")
    }
}
