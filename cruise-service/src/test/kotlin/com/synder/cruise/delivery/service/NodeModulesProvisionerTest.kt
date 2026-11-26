package com.synder.cruise.delivery.service

import java.io.File
import java.time.Duration
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/**
 * What counts as an installed front end, and where to look for one. The bug behind this: the portal
 * only ever looked at the repository root, so accounting — whose front end lives in `frontend/` —
 * reached the agent with no eslint or tsc, and the agent reported the lint step as "not runnable".
 */
class NodeModulesProvisionerTest {
    private val provisioner = NodeModulesProvisioner()

    @TempDir lateinit var repo: File

    private fun pkg(
        path: String,
        installed: Boolean = false,
    ): File {
        val dir = if (path.isEmpty()) repo else File(repo, path).apply { mkdirs() }
        File(dir, "package.json").writeText("""{"name":"${path.ifEmpty { "root" }}"}""")
        if (installed) File(dir, "node_modules/.bin").mkdirs()
        return dir
    }

    private fun names(dirs: List<File>) = dirs.map { it.relativeToOrSelf(repo).path.ifEmpty { "." } }

    @Test
    fun `a nested front end is found, not just the repository root`() {
        pkg("")
        pkg("frontend")

        assertThat(names(provisioner.packageDirs(repo))).containsExactly(".", "frontend")
    }

    @Test
    fun `a repository whose only front end is nested is still found`() {
        // accounting exactly: no root package.json at all.
        pkg("frontend")

        assertThat(names(provisioner.packageDirs(repo))).containsExactly("frontend")
    }

    @Test
    fun `dependency trees are never mistaken for projects`() {
        pkg("")
        File(repo, "node_modules/left-pad").mkdirs()
        File(repo, "node_modules/left-pad/package.json").writeText("{}")

        assertThat(names(provisioner.packageDirs(repo))).containsExactly(".")
    }

    @Test
    fun `the search does not descend forever`() {
        pkg("a/b/c/deep")

        assertThat(provisioner.packageDirs(repo)).isEmpty()
    }

    @Test
    fun `a tree without dot-bin counts as not installed — that is what an interrupted install leaves`() {
        val dir = pkg("frontend")
        File(dir, "node_modules/react").mkdirs()

        assertThat(provisioner.isUsable(dir)).isFalse()
    }

    @Test
    fun `a tree with dot-bin counts as installed`() {
        assertThat(provisioner.isUsable(pkg("frontend", installed = true))).isTrue()
    }

    @Test
    fun `an already installed, unchanged front end is left alone — no npm run, no notes`() {
        val dir = pkg("frontend", installed = true)
        File(dir, "package-lock.json").writeText("""{"lockfileVersion":3}""")
        // The stamp the last successful install would have written for exactly this lockfile.
        File(dir, "node_modules/.cruise-install-stamp")
            .writeText(
                java.security.MessageDigest
                    .getInstance("SHA-256")
                    .digest(File(dir, "package-lock.json").readBytes())
                    .joinToString("") { "%02x".format(it) },
            )

        assertThat(provisioner.ensureInstalled(dir.parentFile)).isEmpty()
    }

    @Test
    fun `a repository with no package json at all is a no-op`() {
        assertThat(provisioner.ensureInstalled(repo)).isEmpty()
        assertThat(provisioner.ensureInstalled(File(repo, "does-not-exist"))).isEmpty()
    }

    /** A stand-in for npm at [bin]/npm that runs [script]. */
    private fun fakeNpm(
        bin: File,
        script: String,
    ): File =
        File(bin, "npm").apply {
            writeText("#!/bin/sh\n$script\n")
            setExecutable(true)
        }

    /** Whether [pid] is gone within five seconds — a forced kill lands asynchronously. */
    private fun goneSoon(pid: Long): Boolean {
        val deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos()
        while (System.nanoTime() < deadline) {
            if (!ProcessHandle.of(pid).map { it.isAlive }.orElse(false)) return true
            Thread.sleep(50)
        }
        return false
    }

    /**
     * A hung npm held the refresh — and the clone with it — for good: its output was read to the end before the time limit
     * was looked at, and the end never came while anything it had started still held the pipe. The stand-in prints, starts
     * a child that hangs and waits for it, which is what an install stuck in a lifecycle script looks like.
     */
    @Test
    fun `a hung npm is stopped at its time limit, together with what it started`(
        @TempDir bin: File,
    ) {
        pkg("frontend")
        val childPid = File(bin, "child.pid")
        provisioner.npmCommand = fakeNpm(bin, "echo installing\nsleep 30 &\necho $! > '${childPid.absolutePath}'\nwait").absolutePath
        provisioner.installTimeout = Duration.ofMillis(500)
        val started = System.nanoTime()

        val notes = provisioner.ensureInstalled(repo)

        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(10))
        assertThat(notes).singleElement().asString().contains("frontend: npm install FAILED")
        assertThat(goneSoon(childPid.readText().trim().toLong())).describedAs("the child npm started is killed too").isTrue()
    }

    @Test
    fun `an npm that ends in time installs, and its stamp is written`(
        @TempDir bin: File,
    ) {
        val dir = pkg("frontend")
        provisioner.npmCommand = fakeNpm(bin, "mkdir -p node_modules/.bin").absolutePath

        val notes = provisioner.ensureInstalled(repo)

        assertThat(notes).singleElement().asString().contains("frontend: npm dependencies installed (no node_modules)")
        assertThat(provisioner.isUsable(dir)).isTrue()
        assertThat(File(dir, "node_modules/.cruise-install-stamp")).exists()
    }

    /**
     * A worktree warmed from the clone's node_modules must not copy a tree npm is halfway through rewriting — `npm ci`
     * deletes it first — so the install holds the clone's node_modules lock until it is done.
     */
    @Test
    fun `an install holds the clone's node_modules lock until npm is done`(
        @TempDir bin: File,
    ) {
        val dir = pkg("frontend")
        provisioner.npmCommand =
            fakeNpm(bin, "touch started\nwhile [ ! -f release ]; do sleep 0.05; done\nmkdir -p node_modules/.bin").absolutePath
        val pool = Executors.newSingleThreadExecutor()
        try {
            val install = pool.submit(Callable { provisioner.ensureInstalled(repo) })
            val deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos()
            while (!File(dir, "started").exists() && System.nanoTime() < deadline) Thread.sleep(20)

            assertThat(RepoLocks.tryWithNodeModulesLock(repo, Duration.ofMillis(200)) { }).describedAs("held while npm runs").isFalse()
            File(dir, "release").createNewFile()
            assertThat(install.get(10, TimeUnit.SECONDS)).singleElement().asString().contains("npm dependencies installed")

            assertThat(RepoLocks.tryWithNodeModulesLock(repo, Duration.ofMillis(200)) { }).describedAs("given back after").isTrue()
        } finally {
            pool.shutdownNow()
        }
    }

    /** A package with nothing to install: npm succeeds and leaves no node_modules, where writing the stamp used to throw. */
    @Test
    fun `an npm that succeeds without leaving a node_modules is not an error`(
        @TempDir bin: File,
    ) {
        pkg("frontend")
        provisioner.npmCommand = fakeNpm(bin, "exit 0").absolutePath

        assertThat(provisioner.ensureInstalled(repo)).singleElement().asString().contains("frontend: npm dependencies installed")
    }

    /**
     * With the session sandbox on, the repository's install — its lifecycle scripts are the tenant's code — runs in the
     * project's sandbox: here a stand-in bwrap that says so and runs the command after `--`. Its environment carries no
     * credential.
     */
    @Test
    fun `with the sandbox on, npm runs in the project's sandbox with no credential`(
        @TempDir bin: File,
    ) {
        pkg("frontend")
        val said = File(bin, "said.txt")
        val bwrap =
            File(bin, "bwrap").apply {
                writeText(
                    "#!/bin/sh\necho \"sandboxed\" >> '${said.absolutePath}'\nenv | grep -c TOKEN >> '${said.absolutePath}'\n" +
                        "while [ \"\$1\" != \"--\" ]; do shift; done\nshift\nexec \"\$@\"\n",
                )
                setExecutable(true)
            }
        val layout =
            com.synder.cruise.delivery.process.SandboxLayout(
                system = emptyList(),
                tools = emptyList(),
                reposBase = repo,
                projectRoot = repo,
                rootProject = false,
                temp = File(bin, "tmp").apply { mkdirs() },
                workDir = repo,
            )
        val runs =
            object : com.synder.cruise.delivery.process.AgentRuns {
                override fun refusal(): String? = null

                override fun sandboxed(): Boolean = true

                override fun open(environment: MutableMap<String, String>) =
                    com.synder.cruise.delivery.process.AgentRun(
                        null,
                        null,
                        com.synder.cruise.delivery.process
                            .SandboxConfinement(bwrap.absolutePath, layout),
                    )
            }
        val sandboxed = NodeModulesProvisioner(runs).apply { npmCommand = fakeNpm(bin, "mkdir -p node_modules/.bin").absolutePath }

        val notes = sandboxed.ensureInstalled(repo)

        assertThat(notes).singleElement().asString().contains("frontend: npm dependencies installed")
        assertThat(said.readLines()).first().isEqualTo("sandboxed")
        assertThat(said.readLines()).contains("0")
    }

    /** With the sandbox on and unable to run here, nothing is installed: no npm runs outside it. */
    @Test
    fun `with the sandbox on and unable to run, no npm runs at all`(
        @TempDir bin: File,
    ) {
        pkg("frontend")
        val ran = File(bin, "ran.txt")
        val runs =
            object : com.synder.cruise.delivery.process.AgentRuns {
                override fun refusal(): String = "The session sandbox is on, but it cannot run on this server: bwrap is not installed."

                override fun sandboxed(): Boolean = true

                override fun open(environment: MutableMap<String, String>) = throw LocalSessionRefused(refusal())
            }
        val refused = NodeModulesProvisioner(runs).apply { npmCommand = fakeNpm(bin, "touch '${ran.absolutePath}'").absolutePath }

        val notes = refused.ensureInstalled(repo)

        assertThat(notes).singleElement().asString().contains("frontend: npm install FAILED")
        assertThat(ran).doesNotExist()
    }

    /** A directory a session linked elsewhere is no package of the clone's: npm never runs there. */
    @Test
    fun `a linked directory is not searched for packages`(
        @TempDir elsewhere: File,
    ) {
        File(elsewhere, "package.json").writeText("{}")
        java.nio.file.Files
            .createSymbolicLink(File(repo, "frontend").toPath(), elsewhere.toPath())

        assertThat(provisioner.packageDirs(repo)).isEmpty()
    }
}
