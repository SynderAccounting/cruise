package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.process.ProjectHome
import com.synder.cruise.delivery.repository.DeliveryBugFixPrRepository
import com.synder.cruise.delivery.repository.DeliveryBugFixRepository
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.integration.CredentialResolver
import com.synder.cruise.shared.jpa.BaseEntity
import com.synder.cruise.tenancy.Tenant
import java.io.File
import java.util.UUID
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.io.TempDir
import org.mockito.Mock
import org.mockito.Mockito.`when`
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.quality.Strictness

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class WorkspaceJanitorTest {
    @Mock lateinit var settingsResolver: DeliverySettingsResolver

    @Mock lateinit var credentialResolver: CredentialResolver

    @Mock lateinit var taskRepository: DeliveryTaskRepository

    @Mock lateinit var bugFixPrRepository: DeliveryBugFixPrRepository

    @Mock lateinit var bugFixRepository: DeliveryBugFixRepository

    @TempDir lateinit var base: File

    private lateinit var manager: SessionWorkspaceManager
    private lateinit var janitor: WorkspaceJanitor

    /** When "this portal" started: a run's temporary directory younger than it is a live run's. */
    private var portalStarted = System.currentTimeMillis()

    /** The project the janitor works for: the seed project's, at the base itself, unless a test opens another. */
    private var tenant: Tenant? = Tenant(UUID.randomUUID(), UUID.randomUUID(), "")

    @BeforeEach
    fun setUp() {
        `when`(settingsResolver.getString(DeliverySettingKeys.REPOS_BASE_PATH, "/opt/repos")).thenReturn(base.absolutePath)
        `when`(settingsResolver.getString(DeliverySettingKeys.BASE_BRANCH, "")).thenReturn("main")
        `when`(credentialResolver.resolveOrNull("GITHUB_TOKEN")).thenReturn(null)
        manager = SessionWorkspaceManager(settingsResolver, GitExecutor(), credentialResolver, NodeModulesProvisioner())
        janitor =
            WorkspaceJanitor(
                manager,
                settingsResolver,
                taskRepository,
                bugFixPrRepository,
                bugFixRepository,
                GitExecutor(),
                ProjectHome(settingsResolver) { tenant },
            ) { portalStarted }
    }

    /** Real git repo with one commit on branch "main". */
    private fun initRepo(name: String): File {
        val dir = File(base, name).apply { mkdirs() }
        git(dir, "init", "-b", "main")
        git(dir, "config", "user.email", "t@t")
        git(dir, "config", "user.name", "t")
        File(dir, "README.md").writeText("x")
        git(dir, "add", ".")
        git(dir, "commit", "-m", "init")
        return dir
    }

    private fun git(
        dir: File,
        vararg args: String,
    ): String {
        val p = ProcessBuilder(listOf("git") + args).directory(dir).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText()
        check(p.waitFor() == 0) { "git ${args.joinToString(" ")} failed: $out" }
        return out
    }

    @Test
    fun `janitor parks the main clone on the base branch and cleans junk`() {
        val repo = initRepo("backend")
        git(repo, "checkout", "-b", "ACME-1-AI-x")
        File(repo, ".claude").mkdirs()
        File(repo, ".claude/junk.sh").writeText("leftover")
        File(repo, "untracked.txt").writeText("stash fallout")
        File(repo, "CLAUDE.md").writeText("generated repo guide") // untracked bot aid — must NOT be scrubbed
        `when`(taskRepository.findByPhaseNot(DeliveryPhase.DONE)).thenReturn(emptyList())
        `when`(bugFixPrRepository.findByMergedFalseAndClosedFalse()).thenReturn(emptyList())

        janitor.sweep()

        assertEquals("main", git(repo, "rev-parse", "--abbrev-ref", "HEAD").trim())
        assertFalse(File(repo, ".claude").exists())
        assertFalse(File(repo, "untracked.txt").exists())
        assertTrue(File(repo, "CLAUDE.md").exists(), "CLAUDE.md must survive the janitor clean")
    }

    @Test
    fun `janitor removes orphaned groups and keeps live ones`() {
        initRepo("backend")
        manager.prepare("backend", "ACME-1-AI-x", WorkspaceSpec.Branch("ACME-1-AI-x", "main"))
        manager.prepare("backend", "ACME-9-AI-dead", WorkspaceSpec.Branch("ACME-9-AI-dead", "main"))
        val liveTask = DeliveryTask(issueKey = "ACME-1", phase = DeliveryPhase.IMPLEMENT)
        val idField =
            BaseEntity::class.java
                .getDeclaredField("id")
                .apply { isAccessible = true }
        idField.set(liveTask, UUID.randomUUID())
        liveTask.repoTargets.add(DeliveryRepoTarget(taskId = liveTask.id!!, repo = "backend", branch = "ACME-1-AI-x"))
        `when`(taskRepository.findByPhaseNot(DeliveryPhase.DONE)).thenReturn(listOf(liveTask))
        `when`(bugFixPrRepository.findByMergedFalseAndClosedFalse()).thenReturn(emptyList())

        janitor.sweep()

        assertTrue(File(base, ".worktrees/ACME-1-AI-x").exists())
        assertFalse(File(base, ".worktrees/ACME-9-AI-dead").exists())
    }

    /** The exclude list grew by a line per task and per bug, for good; the janitor takes out those that are over. */
    @Test
    fun `janitor drops the documents exclusions of tasks and bug fixes that are over`() {
        val repo = initRepo("backend")
        File(repo, ".git/info/exclude").writeText("CLAUDE.md\ndocs/ACME-1/\ndocs/ACME-9/\ndocs/ACME-2/\ndocs/ACME-3/\n")
        `when`(taskRepository.findByPhaseNot(DeliveryPhase.DONE))
            .thenReturn(listOf(DeliveryTask(issueKey = "ACME-1", phase = DeliveryPhase.IMPLEMENT)))
        `when`(bugFixPrRepository.findByMergedFalseAndClosedFalse()).thenReturn(emptyList())
        `when`(bugFixRepository.findLiveBugKeys(WorkspaceJanitor.LIVE_FIX_STATUSES)).thenReturn(listOf("ACME-2"))

        janitor.sweep()

        assertEquals(listOf("CLAUDE.md", "docs/ACME-1/", "docs/ACME-2/"), File(repo, ".git/info/exclude").readLines())
    }

    @Test
    fun `janitor parks a dirty main clone that stands on another branch`() {
        val repo = initRepo("backend")
        git(repo, "checkout", "-b", "ACME-1-AI-x")
        File(repo, "README.md").writeText("branch version")
        git(repo, "add", ".")
        git(repo, "commit", "-m", "branch change") // README now DIFFERS between branch and main...
        File(repo, "README.md").writeText("uncommitted change") // ...and is dirty — a plain checkout refuses
        `when`(taskRepository.findByPhaseNot(DeliveryPhase.DONE)).thenReturn(emptyList())
        `when`(bugFixPrRepository.findByMergedFalseAndClosedFalse()).thenReturn(emptyList())

        janitor.sweep()

        assertEquals("main", git(repo, "rev-parse", "--abbrev-ref", "HEAD").trim())
    }

    /**
     * At the start no run is alive, so every run's temporary directory goes; the scratch of a task or a fix
     * that is over goes too, a live one's stays. A link left there is deleted as itself. A project's home is made.
     */
    @Test
    fun `janitor makes the project's home and deletes the leftovers of runs a restart ended`() {
        tenant = Tenant(UUID.randomUUID(), UUID.randomUUID(), "acme-web")
        val live = DeliveryTask(issueKey = "ACME-1", phase = DeliveryPhase.IMPLEMENT)
        BaseEntity::class.java
            .getDeclaredField("id")
            .apply { isAccessible = true }
            .set(live, UUID.randomUUID())
        `when`(taskRepository.findByPhaseNot(DeliveryPhase.DONE)).thenReturn(listOf(live))
        `when`(bugFixPrRepository.findByMergedFalseAndClosedFalse()).thenReturn(emptyList())
        `when`(bugFixRepository.findLiveBugKeys(WorkspaceJanitor.LIVE_FIX_STATUSES)).thenReturn(listOf("BUG-1"))
        val outside = File(base, "outside").apply { mkdirs() }
        val kept = File(outside, "kept.txt").apply { writeText("not a run's") }
        File(base, ".tmp/run-1/gradle").mkdirs()
        java.nio.file.Files
            .createSymbolicLink(File(base, ".tmp/run-2").toPath(), outside.toPath())
        val young = File(base, ".tmp/run-3").apply { mkdirs() }
        File(base, ".tmp/run-1").setLastModified(System.currentTimeMillis() - 60_000)
        java.nio.file.Files
            .setLastModifiedTime(
                young.toPath(),
                java.nio.file.attribute.FileTime
                    .fromMillis(System.currentTimeMillis() + 60_000),
            )
        // A second ahead: run-2's link keeps the time it was made, which can fall in this very millisecond.
        portalStarted = System.currentTimeMillis() + 1_000
        val dirs =
            listOf(
                ".qa-handover/${live.id}",
                ".qa-handover/${UUID.randomUUID()}",
                ".bugfix-scratch/BUG-1-r2",
                ".bugfix-scratch/BUG-7-r0",
                ".jira-scratch/ACME-1",
                ".jira-scratch/ACME-9",
            ).associateWith { File(base, it).apply { mkdirs() } }

        janitor.sweep()

        assertTrue(File(base, ".home").isDirectory, "the project's home is made")
        assertEquals(listOf("run-3"), File(base, ".tmp").list().orEmpty().toList(), "a run started since the portal did keeps its directory")
        assertTrue(kept.exists(), "a link is deleted as itself, never followed")
        assertEquals(
            listOf(".qa-handover/${live.id}", ".bugfix-scratch/BUG-1-r2", ".jira-scratch/ACME-1"),
            dirs.filterValues { it.exists() }.keys.toList(),
        )
    }

    /**
     * A container a session turned into a link — to a sibling project, to the repositories' base — is deleted as itself:
     * nothing it points at is listed or deleted.
     */
    @Test
    fun `janitor deletes a container that is a link as itself, never what it points at`() {
        tenant = Tenant(UUID.randomUUID(), UUID.randomUUID(), "acme-web")
        `when`(taskRepository.findByPhaseNot(DeliveryPhase.DONE)).thenReturn(emptyList())
        `when`(bugFixPrRepository.findByMergedFalseAndClosedFalse()).thenReturn(emptyList())
        `when`(bugFixRepository.findLiveBugKeys(WorkspaceJanitor.LIVE_FIX_STATUSES)).thenReturn(emptyList())
        val sibling = File(base.parentFile, "${base.name}-sibling").apply { mkdirs() }
        val siblingFile = File(sibling, "ACME-9/secret.txt").apply { parentFile.mkdirs() }.apply { writeText("the sibling's") }
        val baseFile = File(base, "core-file.txt").apply { writeText("the base's") }
        java.nio.file.Files
            .createSymbolicLink(File(base, ".qa-handover").toPath(), sibling.toPath())
        java.nio.file.Files
            .createSymbolicLink(File(base, ".jira-scratch").toPath(), base.toPath())
        java.nio.file.Files
            .createSymbolicLink(File(base, ".tmp").toPath(), sibling.toPath())
        portalStarted = System.currentTimeMillis() + 60_000

        janitor.sweep()

        assertTrue(siblingFile.exists(), "a sibling project's file stays")
        assertTrue(baseFile.exists(), "the base's file stays")
        for (link in listOf(".qa-handover", ".jira-scratch", ".tmp")) {
            assertFalse(
                java.nio.file.Files
                    .exists(File(base, link).toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS),
                "$link goes as itself",
            )
        }
        sibling.deleteRecursively()
    }
}
