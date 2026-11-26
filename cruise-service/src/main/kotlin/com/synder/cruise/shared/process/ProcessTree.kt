package com.synder.cruise.shared.process

/**
 * Stops a process the portal started together with the processes still in its tree — an agent session's CLI and a
 * running build's Gradle client, npm and the shells it ran; a git and its remote helper. Killing the CLI alone left those
 * running: they hold memory, CPU and the output pipe long after the session was over.
 *
 * Only what is still in the tree: a process re-parented away is not found. A Gradle daemon is one — the `./gradlew` client
 * that started it exits, the daemon goes to the container's PID 1 (the portal's JVM), and later builds reuse it — so a
 * reused daemon only loses its client here; [com.synder.cruise.delivery.service.GradleDaemons] stops it apart.
 *
 * The tree is read while its root is alive — once the root is gone its children belong to init and are nobody's
 * descendants any more — then the root is killed first, so it starts nothing new, and then each process of the tree, each
 * one's own descendants read again just before it goes: what one of them started since the first read goes with it.
 * SIGKILL throughout (`destroyForcibly`): a session being stopped has nothing to finish. Linux and macOS alike.
 */
object ProcessTree {
    /** Kills [process] and every process it started; never throws. */
    fun kill(process: Process) = kill(process.toHandle())

    /** Kills [root] and every process it started; never throws. */
    fun kill(root: ProcessHandle) {
        val tree = descendantsOf(root)
        runCatching { root.destroyForcibly() }
        tree.forEach { member ->
            descendantsOf(member).forEach { runCatching { it.destroyForcibly() } }
            runCatching { member.destroyForcibly() }
        }
    }

    /** Every process [handle] started, and they started, as the system reports them now; none when it will not say. */
    private fun descendantsOf(handle: ProcessHandle): List<ProcessHandle> = runCatching { handle.descendants().toList() }.getOrDefault(emptyList())
}
