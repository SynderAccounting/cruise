package com.synder.cruise.shared.process

import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.ValueLayout
import mu.KotlinLogging
import org.springframework.boot.context.event.ApplicationEnvironmentPreparedEvent
import org.springframework.context.ApplicationListener

private val logger = KotlinLogging.logger {}

/**
 * Makes the portal's process non-dumpable (`prctl(PR_SET_DUMPABLE, 0)`), so no other process of the same OS user can read
 * its environment (`/proc/<pid>/environ`: the database password, the JWT secret) or its memory. Agent sessions run as that
 * user with every permission, so [ChildProcesses] withholding the secrets is not enough alone. Child processes are
 * unaffected (each exec makes a process dumpable again); `jcmd` and `jstack` cannot attach, but `kill -3 1` still
 * prints a thread dump to the container log.
 *
 * Registered in `main()` only, never through spring.factories, so no test JVM runs it: a non-dumpable test worker could
 * break Mockito's self-attach for every later test. It runs after logging is set up and before any bean, so before any
 * session, and never stops the start: a failure is a warning. `CRUISE_PROCESS_HARDENING=off` (false, 0, no) skips it.
 */
class ProcessHardening internal constructor(
    private val osName: String,
    private val prctl: (option: Int, arg: Long) -> Int,
) : ApplicationListener<ApplicationEnvironmentPreparedEvent> {
    constructor() : this(System.getProperty("os.name"), ::nativePrctl)

    enum class Outcome { APPLIED, SWITCHED_OFF, NOT_LINUX, FAILED }

    override fun onApplicationEvent(event: ApplicationEnvironmentPreparedEvent) {
        // Guarded on its own: a value Spring cannot resolve throws, and nothing here may stop the start.
        val switch =
            try {
                event.environment.getProperty(SWITCH)
            } catch (e: Exception) {
                logger.warn { "process hardening: $SWITCH could not be read (${e.message}) - left on" }
                null
            }
        apply(switch)
    }

    /** Makes the process non-dumpable unless [switch] turns that off; says how it went in the log, and never throws. */
    internal fun apply(switch: String?): Outcome {
        if (switch?.trim()?.lowercase()?.let { it in OFF } == true) {
            logger.warn { "process hardening: switched off ($SWITCH=$switch) - processes the portal starts can read its environment" }
            return Outcome.SWITCHED_OFF
        }
        if (!osName.startsWith("Linux")) {
            logger.info { "process hardening: skipped on $osName - only Linux has a /proc to close" }
            return Outcome.NOT_LINUX
        }
        return try {
            val set = prctl(PR_SET_DUMPABLE, 0)
            val dumpable = prctl(PR_GET_DUMPABLE, 0)
            if (set == 0 && dumpable == 0) {
                logger.info {
                    "process hardening: the portal's process is not dumpable - its environment and memory are closed to the " +
                        "processes it starts"
                }
                Outcome.APPLIED
            } else {
                logger.warn { "process hardening: prctl answered $set and the process is still dumpable ($dumpable) - starting without it" }
                Outcome.FAILED
            }
        } catch (e: Throwable) {
            logger.warn {
                "process hardening: could not make the process non-dumpable (${e.javaClass.simpleName}: ${e.message}) - " +
                    "starting without it"
            }
            Outcome.FAILED
        }
    }

    companion object {
        /** The off switch: off, false, 0 or no. */
        const val SWITCH = "CRUISE_PROCESS_HARDENING"
        private val OFF = setOf("off", "false", "0", "no")
        private const val PR_GET_DUMPABLE = 3
        private const val PR_SET_DUMPABLE = 4
    }
}

/**
 * `prctl(option, arg, 0, 0, 0)` through FFM, declared variadic as libc declares it: on some ABIs a variadic argument travels
 * differently from a fixed one.
 */
private fun nativePrctl(
    option: Int,
    arg: Long,
): Int {
    val linker = Linker.nativeLinker()
    val prctl = linker.defaultLookup().find("prctl").orElseThrow { IllegalStateException("libc has no prctl") }
    val handle =
        linker.downcallHandle(
            prctl,
            FunctionDescriptor.of(
                ValueLayout.JAVA_INT,
                ValueLayout.JAVA_INT,
                ValueLayout.JAVA_LONG,
                ValueLayout.JAVA_LONG,
                ValueLayout.JAVA_LONG,
                ValueLayout.JAVA_LONG,
            ),
            Linker.Option.firstVariadicArg(1),
        )
    return handle.invokeWithArguments(option, arg, 0L, 0L, 0L) as Int
}
