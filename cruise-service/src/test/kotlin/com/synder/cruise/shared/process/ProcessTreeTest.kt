package com.synder.cruise.shared.process

import java.io.File
import java.util.concurrent.TimeUnit
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/**
 * A stopped process takes everything it started with it: a child that started a grandchild — a CLI, the Gradle it ran and
 * the test JVM Gradle forked — and the grandchild outlived both when only the first was killed. `/bin/sh` and `sleep` only,
 * so the same on Linux and macOS.
 */
class ProcessTreeTest {
    @TempDir lateinit var tmp: File

    private val started = mutableListOf<ProcessHandle>()

    @AfterEach
    fun tearDown() {
        started.forEach { it.destroyForcibly() }
    }

    @Test
    fun `killing a process kills its child and the grandchild the child started`() {
        val tree = spawnTree(tmp)
        started += listOf(tree.root.toHandle(), tree.child, tree.grandchild)

        ProcessTree.kill(tree.root)

        assertGone(tree.root.toHandle(), "the process itself")
        assertGone(tree.child, "its child")
        assertGone(tree.grandchild, "its grandchild")
    }

    @Test
    fun `a process that has already ended is no error`() {
        val done = ChildProcesses.builder(listOf("/bin/sh", "-c", "exit 0")).start()
        done.waitFor(5, TimeUnit.SECONDS)

        ProcessTree.kill(done)

        assertThat(done.isAlive).isFalse()
    }

    private fun assertGone(
        handle: ProcessHandle,
        what: String,
    ) {
        handle.onExit().get(5, TimeUnit.SECONDS)
        assertThat(handle.isAlive).describedAs(what).isFalse()
    }

    /** The three processes of [spawnTree]. */
    class Tree(
        val root: Process,
        val child: ProcessHandle,
        val grandchild: ProcessHandle,
    )

    companion object {
        /**
         * A shell whose child shell starts a `sleep` — its grandchild — and writes the grandchild's pid to a file in [dir];
         * answered once all three run. Each shell waits for what it started, as a CLI waits for its build.
         */
        fun treeCommand(pidFile: File): List<String> =
            listOf("/bin/sh", "-c", "/bin/sh -c 'sleep 300 & echo \$! > ${pidFile.absolutePath}; wait' & wait")

        /** The grandchild [treeCommand] wrote to [pidFile], once it has; fails after five seconds. */
        fun grandchildOf(pidFile: File): ProcessHandle {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (System.nanoTime() < deadline) {
                val pid =
                    pidFile
                        .takeIf { it.isFile }
                        ?.readText()
                        ?.trim()
                        ?.toLongOrNull()
                if (pid != null) return ProcessHandle.of(pid).orElseThrow { AssertionError("grandchild $pid is gone already") }
                Thread.sleep(20)
            }
            throw AssertionError("the grandchild never started")
        }

        fun spawnTree(dir: File): Tree {
            val pidFile = File(dir, "grandchild-${System.nanoTime()}.pid")
            val root = ChildProcesses.builder(treeCommand(pidFile)).start()
            val grandchild = grandchildOf(pidFile)
            val child =
                root
                    .toHandle()
                    .children()
                    .findFirst()
                    .orElseThrow { AssertionError("the child shell is not running") }
            return Tree(root, child, grandchild)
        }
    }
}
