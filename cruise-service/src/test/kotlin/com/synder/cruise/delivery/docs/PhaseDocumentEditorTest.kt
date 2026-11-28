package com.synder.cruise.delivery.docs

import com.synder.cruise.audit.AuditNote
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.external.service.ExternalAgentDispatchService
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.delivery.service.AgentSessionManager
import com.synder.cruise.delivery.service.GitExecutor
import com.synder.cruise.delivery.service.PhaseStarts
import com.synder.cruise.delivery.service.SessionWorkspaceManager
import com.synder.cruise.delivery.service.TaskGitHubIdentityService
import com.synder.cruise.delivery.service.appendedTo
import com.synder.cruise.delivery.service.noPersonalTokens
import com.synder.cruise.delivery.service.ownerWithGithubToken
import com.synder.cruise.delivery.service.taskLogSpy
import com.synder.cruise.delivery.service.textAppendedTo
import com.synder.cruise.integration.CredentialResolver
import com.synder.cruise.integration.github.GitHubClient
import com.synder.cruise.shared.exception.NotFoundException
import com.synder.cruise.shared.jpa.BaseEntity
import java.io.File
import java.util.Optional
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assumptions.assumeFalse
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.mockito.Mockito
import org.springframework.http.HttpStatus
import org.springframework.web.server.ResponseStatusException

/** A person's edit of the document of the phase waiting for approval, written everywhere the document lives. */
class PhaseDocumentEditorTest {
    @TempDir lateinit var base: File

    private val old = "# Research\nThe sync fails.\nIt fails on refunds.\n"
    private val new = "# Research\nThe sync fails.\nIt fails on partial refunds only.\n"
    private val other = "# Research\nThe sync fails on every refund.\n"

    private val task =
        DeliveryTask(issueKey = "ACME-9", phase = DeliveryPhase.RESEARCH, phaseStatus = PhaseStatus.WAITING_APPROVAL).apply {
            BaseEntity::class.java
                .getDeclaredField("id")
                .apply { isAccessible = true }
                .set(this, UUID.randomUUID())
            repoTargets.add(DeliveryRepoTarget(taskId = id!!, repo = "core", branch = "ACME-9-AI-x"))
        }

    // What each test sets: where the document is, what the services answer.
    private var current: String? = old
    private var gitTarget = false
    private var contentStore = false
    private var s3Selected = false
    private var s3Down = false
    private var onOrigin: String? = null
    private var worktree: File? = null
    private var catchUp = SessionWorkspaceManager.CatchUp.UP_TO_DATE
    private var preparing = false
    private var busy = false
    private var agentRun = false
    private var storeFails = false
    private var findFails = false
    private var putFails = false

    /** From which call on isBusy / isPreparing answer true — a session or a start arriving while an edit is saved. */
    private var busyFromCall = Int.MAX_VALUE
    private var preparingFromCall = Int.MAX_VALUE
    private var busyCalls = 0
    private var preparingCalls = 0

    /** Run as the store is about to take a copy — where a test holds one save while another arrives. */
    @Volatile private var holdSave: () -> Unit = {}
    private val puts = mutableListOf<String>()

    /** What reached GitHub and the working copy, in the order it did. */
    private val events = mutableListOf<String>()

    /** The GitHub token override in force on each call — null is the portal's own token. */
    private val tokens = mutableMapOf<String, String?>()

    private val tasks: DeliveryTaskRepository =
        Mockito.mock(DeliveryTaskRepository::class.java) { call ->
            if (call.method.name == "findById") Optional.ofNullable(task.takeIf { call.arguments[0] == it.id }) else null
        }
    private val taskLog = taskLogSpy(tasks)
    private val targets: DocumentStorageTargets =
        Mockito.mock(DocumentStorageTargets::class.java) { call ->
            when (call.method.name) {
                "git" -> gitTarget
                "anyContentStore" -> contentStore || s3Selected
                "s3" -> s3Selected
                else -> null
            }
        }

    /** S3 as an outage leaves it: holding what it held, and answering nothing — not even a listing — while [s3Down]. */
    private val s3 =
        object : PhaseDocumentStore by LocalPhaseDocumentStore({ File(base, ".s3") }) {
            private val bucket = LocalPhaseDocumentStore { File(base, ".s3") }

            override fun sourceName() = "S3"

            override fun list(
                issueKey: String,
                repo: String,
            ): List<String> = up { bucket.list(issueKey, repo) }

            override fun read(
                issueKey: String,
                repo: String,
                fileName: String,
            ): String? = up { bucket.read(issueKey, repo, fileName) }

            override fun save(
                issueKey: String,
                repo: String,
                fileName: String,
                content: String,
            ) = up { bucket.save(issueKey, repo, fileName, content) }

            private fun <T> up(call: () -> T): T {
                check(!s3Down) { "S3 answered 503" }
                return call()
            }
        }

    /** The store the portal runs with, over [s3] and the portal's own directory — the one [store] stands in for elsewhere. */
    private val router = RoutingPhaseDocumentStore(targets, { s3 }, { LocalPhaseDocumentStore { File(base, ".docs") } })
    private val store =
        object : PhaseDocumentStore by LocalPhaseDocumentStore({ File(base, ".docs") }) {
            override fun saveOwnCopy(
                issueKey: String,
                repo: String,
                fileName: String,
                content: String,
            ) {
                check(!storeFails) { "S3 answered 503" }
                holdSave()
                LocalPhaseDocumentStore { File(base, ".docs") }.saveOwnCopy(issueKey, repo, fileName, content)
                saves++
            }
        }

    /** The copies [store] took. */
    private var saves = 0

    private fun editor(
        identity: TaskGitHubIdentityService = noPersonalTokens(),
        documents: PhaseDocumentStore = store,
    ) = PhaseDocumentEditor(
        tasks,
        Mockito.mock(AgentSessionManager::class.java) { call -> if (call.method.name == "isBusy") busy || ++busyCalls >= busyFromCall else null },
        Mockito.mock(PhaseStarts::class.java) { call ->
            if (call.method.name == "isPreparing") preparing || ++preparingCalls >= preparingFromCall else null
        },
        Mockito.mock(ExternalAgentDispatchService::class.java) { call -> if (call.method.name == "hasActiveExternal") agentRun else null },
        Mockito.mock(PhaseDocumentReader::class.java) { call ->
            // The store first, as the reader asks it: a copy there is what every reader sees; [current] stands for the rest.
            if (call.method.name == "read") {
                (documents.read("ACME-9", "core", "research.md") ?: current)?.let { mapOf("research.md" to it) } ?: emptyMap<String, String>()
            } else {
                null
            }
        },
        documents,
        targets,
        Mockito.mock(SessionWorkspaceManager::class.java) { call ->
            when (call.method.name) {
                "sessionDirOrNull" -> worktree
                "mainCloneOf" -> File(base, call.arguments[0] as String)
                "catchUpWithOrigin" -> {
                    tokens["catchUpWithOrigin"] = CredentialResolver.overrideOf("GITHUB_TOKEN")
                    events += "catchUp ${call.arguments[0]} ${call.arguments[1]}"
                    // A fast-forward brings the branch's text into the copy, as the real one would.
                    if (catchUp == SessionWorkspaceManager.CatchUp.FAST_FORWARDED) {
                        worktree?.let { File(it, "docs/ACME-9/research.md") }?.takeIf { it.isFile }?.writeText(onOrigin.orEmpty())
                    }
                    catchUp
                }
                else -> null
            }
        },
        GitExecutor(),
        Mockito.mock(GitHubClient::class.java) { call ->
            when (call.method.name) {
                "findFileContent" -> {
                    tokens["findFileContent"] = CredentialResolver.overrideOf("GITHUB_TOKEN")
                    check(!findFails) { "GitHub answered 500" }
                    onOrigin
                }
                "putFileContent" -> {
                    tokens["putFileContent"] = CredentialResolver.overrideOf("GITHUB_TOKEN")
                    check(!putFails) { "GitHub answered 409" }
                    puts += "${call.arguments[2]}|${call.arguments[4]}|${call.arguments[5]}"
                    events += "put ${call.arguments[2]}"
                    onOrigin = call.arguments[4] as String
                    "sha"
                }
                else -> null
            }
        },
        identity,
        // Every setting its default, but the GitHub organization, which has none.
        Mockito.mock(DeliverySettingsResolver::class.java) { call ->
            if (call.arguments.getOrNull(0) == DeliverySettingKeys.GITHUB_ORG) "acme-org" else call.arguments.getOrNull(1)
        },
        taskLog,
    )

    /** A Save of [content], opened at the old text, by [by] — through [via], a fresh editor unless a test shares one. */
    private fun edit(
        content: String = new,
        by: String = "kate@acme.example",
        repo: String = "core",
        phase: DeliveryPhase = DeliveryPhase.RESEARCH,
        taskId: UUID = task.id!!,
        via: PhaseDocumentEditor = editor(),
    ) = via.edit(taskId, phase, repo, content, DocumentHash.of(old), by)

    /** How many accounts of an edit the task log holds. */
    private fun notes() = taskLog.appendedTo(task).count { it.contains(" edited by ") }

    /** What the answer tells the person when the portal's working copy of core kept the old text, for [why]. */
    private fun staleCopy(why: String) =
        "The portal's working copy of core still has the old research.md ($why) — the tab may show the old text until it catches up."

    /**
     * An edit leaves an [AuditNote] for the audit row; in production [com.synder.cruise.audit.AuditAspect] takes (and
     * thereby clears) it on the way out. There is no aspect here, so the note would stay on the shared JUnit thread and
     * leak into whatever test class runs next — AuditNoteTest asserts an untouched thread is clean.
     */
    @AfterEach
    fun drainAuditNote() {
        AuditNote.take()
    }

    /** A real git working copy holding docs/ACME-9/research.md, committed. */
    private fun gitWorktree(): File {
        val dir = File(base, ".worktrees/ACME-9-AI-x/core").apply { mkdirs() }
        git(dir, "init", "-b", "ACME-9-AI-x")
        git(dir, "config", "user.email", "bot@acme.example")
        git(dir, "config", "user.name", "Cruise")
        File(dir, "docs/ACME-9").mkdirs()
        File(dir, "docs/ACME-9/research.md").writeText(old)
        git(dir, "add", ".")
        git(dir, "commit", "-m", "ACME-9: Research phase complete")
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
    fun `an edit is refused, with nothing written, unless the phase waits for approval and nothing works on the task`() {
        worktree = gitWorktree()
        val refusals =
            listOf<Pair<() -> Unit, String>>(
                { task.phaseStatus = PhaseStatus.RUNNING } to "waiting for approval",
                { task.phase = DeliveryPhase.DESIGN } to "waiting for approval",
                { preparing = true } to "is being prepared",
                { busy = true } to "A session is working",
                { agentRun = true } to "An agent's run",
                { current = "# Research\nSomebody else's edit.\n" } to
                    "ACME-9: research.md changed since you opened it — copy your text, open it again and paste what you still need",
            )
        for ((refusal, said) in refusals) {
            task.phase = DeliveryPhase.RESEARCH
            task.phaseStatus = PhaseStatus.WAITING_APPROVAL
            preparing = false
            busy = false
            agentRun = false
            current = old
            refusal()

            assertThatThrownBy { edit() }.isInstanceOf(IllegalStateException::class.java).hasMessageContaining(said)
        }
        assertThatThrownBy { edit(content = "  ") }.isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("cannot be empty")
        assertThat(File(worktree, "docs/ACME-9/research.md").readText()).isEqualTo(old)
        assertThat(git(worktree!!, "log", "--format=%s")).doesNotContain("edited in Cruise")
        assertThat(store.list("ACME-9", "core")).isEmpty()
        assertThat(taskLog.textAppendedTo(task)).isEmpty()
        assertThat(AuditNote.take()).describedAs("no note for a refusal: its audit row is the refusal's message").isNull()
    }

    @Test
    fun `with the branch not a target, the working copy and the selected store get the text`() {
        contentStore = true
        worktree = File(base, ".worktrees/ACME-9-AI-x/core/docs/ACME-9").apply { mkdirs() }.parentFile.parentFile
        File(worktree, "docs/ACME-9/research.md").writeText(old)

        val outcome = edit()

        assertThat(outcome.writtenTo).containsExactly("working copy", "store")
        assertThat(AuditNote.take()).describedAs("the audit row").isEqualTo("ACME-9: research.md (core) edited — working copy, store")
        assertThat(File(worktree, "docs/ACME-9/research.md").readText()).isEqualTo(new)
        assertThat(store.read("ACME-9", "core", "research.md")).isEqualTo(new)
        assertThat(File(worktree, "docs/ACME-9").list()).describedAs("no staged file left beside it").containsExactly("research.md")
        assertThat(worktree!!.parentFile.list()).describedAs("nor above the working copy, where it was staged").containsExactly("core")
    }

    @Test
    fun `a document only in the working copy is committed there, with the editor in the message`() {
        gitTarget = true
        worktree = gitWorktree()

        val outcome = edit()

        assertThat(outcome.writtenTo).containsExactly("working copy")
        assertThat(git(worktree!!, "show", "HEAD:docs/ACME-9/research.md")).isEqualTo(new)
        assertThat(git(worktree!!, "log", "-1", "--format=%s").trim()).isEqualTo("ACME-9: research.md edited in Cruise by kate@acme.example")
        assertThat(git(worktree!!, "status", "--porcelain").trim()).isEmpty()
        assertThat(puts).isEmpty()
    }

    @Test
    fun `a document on origin is committed through the API, and the working copy catches up`() {
        gitTarget = true
        onOrigin = old
        worktree = gitWorktree()
        catchUp = SessionWorkspaceManager.CatchUp.FAST_FORWARDED

        val outcome = edit()

        assertThat(outcome.writtenTo).containsExactly("GitHub")
        assertThat(puts).containsExactly("docs/ACME-9/research.md|$new|ACME-9: research.md edited in Cruise by kate@acme.example")
        assertThat(events).describedAs("the copy is brought to the commit once it exists").containsExactly(
            "put docs/ACME-9/research.md",
            "catchUp core ACME-9-AI-x",
        )
        assertThat(File(worktree, "docs/ACME-9/research.md").readText()).describedAs("brought by the catch-up").isEqualTo(new)
        assertThat(git(worktree!!, "log", "--format=%s")).describedAs("not a second write of the editor's own").doesNotContain("edited in Cruise")
        assertThat(taskLog.textAppendedTo(task)).doesNotContain("did not take the edit")
        assertThat(outcome.warnings).isEmpty()
        assertThat(AuditNote.take()).isEqualTo("ACME-9: research.md (core) edited — GitHub")
        assertThat(store.list("ACME-9", "core")).describedAs("a store that never held it, with none selected").isEmpty()
    }

    @Test
    fun `a branch holding a text other than the one opened is replaced, and the log says so`() {
        gitTarget = true
        onOrigin = "# Research\nA text nobody opened.\n"

        edit()

        assertThat(puts).hasSize(1)
        val log = taskLog.textAppendedTo(task)
        val replaced =
            "--- the branch had a research.md (core) other than the one kate@acme.example opened — it was replaced; " +
                "the earlier text is in the branch's history ---"
        assertThat(log).contains(replaced)
        assertThat(log.indexOf(replaced)).describedAs("after the edit's own note").isGreaterThan(log.indexOf("edited by kate@acme.example"))
    }

    @Test
    fun `a working copy that moved on from origin keeps the old text, and the log and the answer say so`() {
        gitTarget = true
        onOrigin = old
        worktree = gitWorktree()
        catchUp = SessionWorkspaceManager.CatchUp.DIVERGED

        val outcome = edit()

        assertThat(taskLog.textAppendedTo(task)).contains("the portal's working copy of core did not take the edit (it has moved on from origin)")
        assertThat(outcome.writtenTo).containsExactly("GitHub")
        assertThat(outcome.warnings).containsExactly(staleCopy("it has moved on from origin"))
    }

    @Test
    fun `a working copy still holding the old text after the catch-up is named in the log and the answer, as a fetch that failed says nothing`() {
        gitTarget = true
        onOrigin = old
        worktree = gitWorktree()
        catchUp = SessionWorkspaceManager.CatchUp.UP_TO_DATE

        val outcome = edit()

        assertThat(
            taskLog.textAppendedTo(task),
        ).contains("the portal's working copy of core did not take the edit (its fetch did not bring the commit)")
        assertThat(outcome.warnings).containsExactly(staleCopy("its fetch did not bring the commit"))
    }

    @Test
    fun `a catch-up answer alone, with no copy holding the document, logs nothing`() {
        gitTarget = true
        onOrigin = old
        catchUp = SessionWorkspaceManager.CatchUp.DIVERGED

        val outcome = edit()

        assertThat(taskLog.textAppendedTo(task)).doesNotContain("did not take the edit")
        assertThat(outcome.warnings).isEmpty()
    }

    @Test
    fun `a retry finding the text already on the branch brings a stale working copy up, or says it did not take the edit`() {
        gitTarget = true
        onOrigin = new // an earlier Save's commit
        worktree = gitWorktree() // still the old text: that Save's fetch failed
        current = old // what the reader finds in the working copy
        catchUp = SessionWorkspaceManager.CatchUp.UP_TO_DATE

        val outcome = edit()

        assertThat(outcome.writtenTo).containsExactly("GitHub")
        assertThat(events).containsExactly("catchUp core ACME-9-AI-x")
        assertThat(puts).isEmpty()
        assertThat(taskLog.textAppendedTo(task)).contains("the portal's working copy of core did not take the edit")
        assertThat(outcome.warnings).containsExactly(staleCopy("its fetch did not bring the commit"))
    }

    @Test
    fun `a session that took the task meanwhile keeps its working copy, and the log says the copy did not take the edit`() {
        gitTarget = true
        onOrigin = old
        worktree = gitWorktree()
        busyFromCall = 2 // free at the checks, taken by the time of the catch-up

        val outcome = edit()

        assertThat(events).describedAs("no catch-up under the session").containsExactly("put docs/ACME-9/research.md")
        assertThat(taskLog.textAppendedTo(task)).contains("the portal's working copy of core did not take the edit (a session is working in it)")
        assertThat(outcome.warnings).containsExactly(staleCopy("a session is working in it"))
    }

    @Test
    fun `a start prepared meanwhile keeps its working copy, and the log says the copy did not take the edit`() {
        gitTarget = true
        onOrigin = old
        worktree = gitWorktree()
        preparingFromCall = 2 // nothing prepared at the checks, a start by the time of the catch-up

        val outcome = edit()

        assertThat(events).describedAs("no catch-up under the start").containsExactly("put docs/ACME-9/research.md")
        assertThat(taskLog.textAppendedTo(task)).contains("the portal's working copy of core did not take the edit (a session is working in it)")
        assertThat(outcome.warnings).containsExactly(staleCopy("a session is working in it"))
    }

    @Test
    fun `a working copy on another branch is left alone, and the edit lands in the portal's own copy`() {
        gitTarget = true
        worktree = gitWorktree()
        git(worktree!!, "checkout", "-b", "other")

        val outcome = edit()

        assertThat(outcome.writtenTo).containsExactly("store")
        assertThat(File(worktree, "docs/ACME-9/research.md").readText()).isEqualTo(old)
        assertThat(git(worktree!!, "log", "--format=%s")).doesNotContain("edited in Cruise")
        assertThat(store.read("ACME-9", "core", "research.md")).isEqualTo(new)
    }

    @Test
    fun `an external analyst's document in the portal's own copy is rewritten there`() {
        store.saveOwnCopy("ACME-9", "core", "research.md", old)

        val outcome = edit()

        assertThat(outcome.writtenTo).containsExactly("store")
        assertThat(store.read("ACME-9", "core", "research.md")).isEqualTo(new)
    }

    @Test
    fun `a Save retried after the store failed finishes without a second commit`() {
        store.saveOwnCopy("ACME-9", "core", "research.md", old)
        gitTarget = true
        onOrigin = old
        contentStore = true
        storeFails = true

        assertThatThrownBy { edit() }.isInstanceOf(ResponseStatusException::class.java).hasMessageContaining("save again to finish")
        storeFails = false
        val outcome = edit()

        assertThat(puts).hasSize(1)
        assertThat(outcome.writtenTo).containsExactly("GitHub", "store")
        assertThat(store.read("ACME-9", "core", "research.md")).isEqualTo(new)
        assertThat(notes()).describedAs("the retry finds the branch holding the text: the save that put it there gave the note").isEqualTo(1)
    }

    @Test
    fun `a second person saving the same text finds it where it is, with no conflict and no note`() {
        gitTarget = true
        onOrigin = old
        contentStore = true
        edit()

        val outcome = edit(by = "tom@acme.example")

        assertThat(outcome.writtenTo).containsExactly("GitHub", "store")
        assertThat(puts).hasSize(1)
        assertThat(saves).describedAs("a selected store is written every time").isEqualTo(2)
        assertThat(notes()).isEqualTo(1)
        assertThat(taskLog.textAppendedTo(task)).doesNotContain("tom@acme.example")
    }

    @Test
    fun `a second person saving another text over the one they opened is refused once the first save landed`() {
        contentStore = true
        edit()

        assertThatThrownBy { edit(content = other) }.isInstanceOf(IllegalStateException::class.java)
        assertThat(store.read("ACME-9", "core", "research.md")).isEqualTo(new)
        assertThat(taskLog.textAppendedTo(task)).doesNotContain("every refund")
    }

    @Test
    fun `a second save waits a bounded time until the first is over, then finds its text and is refused`() {
        contentStore = true
        val saving = CountDownLatch(1)
        val release = CountDownLatch(1)
        holdSave = {
            saving.countDown()
            release.await(5, TimeUnit.SECONDS)
        }
        val shared = editor()
        var landed: DocumentEditOutcome? = null
        var refusal: Throwable? = null
        try {
            val first = thread(isDaemon = true) { landed = edit(via = shared) }
            assertThat(saving.await(5, TimeUnit.SECONDS)).describedAs("the first save reaches the store").isTrue()
            holdSave = {}
            val second =
                thread(isDaemon = true) {
                    refusal = runCatching { edit(content = other, by = "tom@acme.example", via = shared) }.exceptionOrNull()
                }
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (second.state != Thread.State.TIMED_WAITING && System.nanoTime() < deadline) Thread.sleep(5)
            assertThat(second.state).describedAs("the second save waits for the first, for a while at most").isEqualTo(Thread.State.TIMED_WAITING)
            release.countDown()
            first.join(10_000)
            second.join(10_000)
        } finally {
            release.countDown()
        }

        assertThat(landed?.writtenTo).containsExactly("store")
        assertThat(refusal).isInstanceOf(IllegalStateException::class.java).hasMessageContaining("ACME-9: research.md changed since you opened it")
        assertThat(store.read("ACME-9", "core", "research.md")).isEqualTo(new)
    }

    @Test
    fun `a GitHub that cannot be read fails the save, with nothing written`() {
        gitTarget = true
        contentStore = true
        onOrigin = old
        worktree = gitWorktree()
        findFails = true

        assertThatThrownBy { edit() }
            .isInstanceOfSatisfying(ResponseStatusException::class.java) { assertThat(it.statusCode).isEqualTo(HttpStatus.BAD_GATEWAY) }
        assertNothingWritten()
    }

    @Test
    fun `a GitHub that does not take the commit fails the save, with nothing written`() {
        gitTarget = true
        contentStore = true
        onOrigin = old
        worktree = gitWorktree()
        putFails = true

        assertThatThrownBy { edit() }
            .isInstanceOfSatisfying(ResponseStatusException::class.java) { assertThat(it.statusCode).isEqualTo(HttpStatus.BAD_GATEWAY) }
        assertNothingWritten()
    }

    private fun assertNothingWritten() {
        assertThat(puts).isEmpty()
        assertThat(store.list("ACME-9", "core")).isEmpty()
        assertThat(File(worktree, "docs/ACME-9/research.md").readText()).isEqualTo(old)
        assertThat(git(worktree!!, "log", "--format=%s")).doesNotContain("edited in Cruise")
        assertThat(taskLog.textAppendedTo(task)).isEmpty()
    }

    @Test
    fun `GitHub is read, and the working copy fetched, with the portal's token - only the commit carries the owner's`() {
        task.operatorEmail = "owner@acme.example"
        gitTarget = true
        onOrigin = old

        edit(via = editor(ownerWithGithubToken("owner@acme.example", "ghp_owner")))

        assertThat(tokens).isEqualTo(mapOf("findFileContent" to null, "putFileContent" to "ghp_owner", "catchUpWithOrigin" to null))
    }

    @Test
    fun `a local commit is the owner's, as author and as committer`() {
        task.operatorEmail = "owner@acme.example"
        gitTarget = true
        worktree = gitWorktree()

        edit(via = editor(ownerWithGithubToken("owner@acme.example", "ghp_owner")))

        // The helper's GitHub answers no account and its user store knows no name, so the owner's email is both name and address.
        assertThat(git(worktree!!, "log", "-1", "--format=%an <%ae> / %cn <%ce>").trim())
            .isEqualTo("owner@acme.example <owner@acme.example> / owner@acme.example <owner@acme.example>")
    }

    @Test
    fun `a GitHub-only portal rewrites the portal's own copy it holds, beside the branch`() {
        store.saveOwnCopy("ACME-9", "core", "research.md", old)
        gitTarget = true
        onOrigin = old

        val outcome = edit()

        assertThat(outcome.writtenTo).containsExactly("GitHub", "store")
        assertThat(store.read("ACME-9", "core", "research.md")).isEqualTo(new)
    }

    @Test
    fun `a Save keeps failing while the selected store is down, and completes once it is back, with one commit and one note`() {
        gitTarget = true
        onOrigin = old
        contentStore = true
        storeFails = true

        assertThatThrownBy { edit() }
            .isInstanceOfSatisfying(ResponseStatusException::class.java) { assertThat(it.statusCode).isEqualTo(HttpStatus.BAD_GATEWAY) }
            .hasMessageContaining("GitHub")
            .hasMessageContaining("save again to finish")
        assertThat(notes()).isEqualTo(1)

        current = new // the store holds no copy, so the reader now finds the branch's new text
        assertThatThrownBy { edit() }
            .isInstanceOfSatisfying(ResponseStatusException::class.java) { assertThat(it.statusCode).isEqualTo(HttpStatus.BAD_GATEWAY) }
            .hasMessageContaining("save again to finish")
        assertThat(puts).hasSize(1)
        assertThat(notes()).isEqualTo(1)

        storeFails = false
        val outcome = edit()

        assertThat(outcome.writtenTo).containsExactly("GitHub", "store")
        assertThat(store.read("ACME-9", "core", "research.md")).isEqualTo(new)
        assertThat(puts).hasSize(1)
        assertThat(notes()).isEqualTo(1)
    }

    @Test
    fun `with S3 selected and down, the router's listing cannot let a Save pass without it, and a retry once S3 is back completes`() {
        s3.save("ACME-9", "core", "research.md", old) // what S3 held before the outage
        gitTarget = true
        s3Selected = true
        onOrigin = old
        s3Down = true
        val portal = editor(documents = router)

        assertThat(router.list("ACME-9", "core")).describedAs("the router answers for S3 without it").isEmpty()
        assertThatThrownBy { edit(via = portal) }
            .isInstanceOfSatisfying(ResponseStatusException::class.java) { assertThat(it.statusCode).isEqualTo(HttpStatus.BAD_GATEWAY) }
            .hasMessageContaining("GitHub")
            .hasMessageContaining("save again to finish")

        s3Down = false
        assertThat(router.read("ACME-9", "core", "research.md")).describedAs("what readers would serve, had that Save passed").isEqualTo(old)
        val outcome = edit(via = portal)

        assertThat(outcome.writtenTo).containsExactly("GitHub", "store")
        assertThat(router.read("ACME-9", "core", "research.md")).isEqualTo(new)
        assertThat(puts).hasSize(1)
        assertThat(notes()).describedAs("S3 serves the old text again, but the branch already holds the edit").isEqualTo(1)
    }

    @Test
    fun `a store that fails the only copy the edit would have fails the save, nothing saved`() {
        storeFails = true

        assertThatThrownBy { edit() }
            .isInstanceOfSatisfying(ResponseStatusException::class.java) { assertThat(it.statusCode).isEqualTo(HttpStatus.BAD_GATEWAY) }
            .hasMessageContaining("nothing was saved")
        assertThat(taskLog.textAppendedTo(task)).isEmpty()
    }

    @Test
    fun `a local commit git refuses is undone, the file put back as it was`() {
        gitTarget = true
        worktree = gitWorktree()
        // The portal's git runs no hook (PortalGit): what refuses the commit is another git's lock on the index.
        val lock = File(worktree, ".git/index.lock").apply { writeText("") }

        assertThatThrownBy { edit() }
            .isInstanceOfSatisfying(ResponseStatusException::class.java) { assertThat(it.statusCode).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR) }
            .hasMessageContaining("the file was put back as it was")
        lock.delete()
        assertThat(File(worktree, "docs/ACME-9/research.md").readText()).isEqualTo(old)
        assertThat(git(worktree!!, "log", "--format=%s")).doesNotContain("edited in Cruise")
        assertThat(git(worktree!!, "status", "--porcelain").trim()).isEmpty()
        assertThat(taskLog.textAppendedTo(task)).isEmpty()
    }

    @Test
    fun `a working copy whose file cannot be replaced fails the save at the rename, leaving nothing in the tree or beside it`() {
        worktree = File(base, ".worktrees/ACME-9-AI-x/core/docs/ACME-9").apply { mkdirs() }.parentFile.parentFile
        val docs = File(worktree, "docs/ACME-9")
        File(docs, "research.md").writeText(old)
        docs.setWritable(false) // the staged copy is written outside; the rename into docs/ACME-9 is what fails
        try {
            assumeFalse(docs.canWrite(), "a user the directory's permissions do not bind")

            assertThatThrownBy { edit() }
                .isInstanceOfSatisfying(ResponseStatusException::class.java) { assertThat(it.statusCode).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR) }
                .hasMessageContaining("the file is as it was")
        } finally {
            docs.setWritable(true)
        }
        assertThat(File(docs, "research.md").readText()).isEqualTo(old)
        assertThat(docs.list()).containsExactly("research.md")
        assertThat(worktree!!.list()).describedAs("nothing staged inside the tree").containsExactly("docs")
        assertThat(worktree!!.parentFile.list()).describedAs("the staged copy cleared away").containsExactly("core")
        assertThat(taskLog.textAppendedTo(task)).isEmpty()
    }

    @Test
    fun `the replacement is staged outside the working tree, never inside it - with no room outside, the save fails`() {
        worktree = File(base, ".worktrees/ACME-9-AI-x/core/docs/ACME-9").apply { mkdirs() }.parentFile.parentFile
        val docs = File(worktree, "docs/ACME-9")
        File(docs, "research.md").writeText(old)
        val above = worktree!!.parentFile
        above.setWritable(false) // docs/ACME-9 could take a staged file; the directory above the copy cannot
        try {
            assumeFalse(above.canWrite(), "a user the directory's permissions do not bind")

            assertThatThrownBy { edit() }
                .isInstanceOfSatisfying(ResponseStatusException::class.java) { assertThat(it.statusCode).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR) }
                .hasMessageContaining("the file is as it was")
        } finally {
            above.setWritable(true)
        }
        assertThat(File(docs, "research.md").readText()).isEqualTo(old)
        assertThat(docs.list()).containsExactly("research.md")
    }

    @Test
    fun `too long a text, a repository the task does not have, or a phase without a document is refused`() {
        contentStore = true
        assertThatThrownBy { edit(content = "x".repeat(PhaseDocumentEditor.MAX_CHARS + 1)) }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("200000 characters at most")
        assertThat(edit(content = "x".repeat(PhaseDocumentEditor.MAX_CHARS)).writtenTo).describedAs("the longest text taken").containsExactly("store")
        assertThatThrownBy { edit(repo = "accounting") }.isInstanceOf(NotFoundException::class.java)
        task.phase = DeliveryPhase.DONE
        assertThatThrownBy { edit(phase = DeliveryPhase.DONE) }.isInstanceOf(NotFoundException::class.java)
    }

    @Test
    fun `an unknown task, or a document the task does not have, is not found`() {
        assertThatThrownBy { edit(taskId = UUID.randomUUID()) }.isInstanceOf(NotFoundException::class.java)
        current = null
        assertThatThrownBy { edit() }.isInstanceOf(NotFoundException::class.java)
    }

    @Test
    fun `a working copy already saying the text is left as it is, uncommitted and all`() {
        gitTarget = true
        worktree = gitWorktree()
        File(worktree, "docs/ACME-9/research.md").writeText(new) // a change no commit holds yet
        current = new // what the reader finds there

        val outcome = edit()

        assertThat(outcome.writtenTo).containsExactly("working copy")
        assertThat(git(worktree!!, "log", "--format=%s")).doesNotContain("edited in Cruise")
        assertThat(notes()).isZero()
    }

    @Test
    fun `an unchanged save finds the portal's own copy in place, and rewrites nothing`() {
        store.saveOwnCopy("ACME-9", "core", "research.md", old)

        val outcome = edit(content = old)

        assertThat(outcome.writtenTo).containsExactly("store")
        assertThat(saves).describedAs("only the copy the test put there").isEqualTo(1)
        assertThat(taskLog.textAppendedTo(task)).isEmpty()
    }

    @Test
    fun `an unchanged document writes nothing`() {
        assertThat(edit(content = old).writtenTo).isEmpty()
        assertThat(taskLog.textAppendedTo(task)).isEmpty()
        assertThat(AuditNote.take()).describedAs("the audit row").isEqualTo("ACME-9: research.md (core) edited — nothing changed")
    }

    @Test
    fun `the log names the editor and shows the changed lines, 40 at most`() {
        contentStore = true

        edit()

        assertThat(taskLog.textAppendedTo(task)).contains(
            "--- research.md (core) edited by kate@acme.example: +1 -1 ---\n- It fails on refunds.\n+ It fails on partial refunds only.\n",
        )
        val long = editor().editNote("plan.md", "core", "kate@acme.example", "a", (1..50).joinToString("\n") { "line $it" })
        assertThat(long).contains("+50 -1", "+ line 39", "… 11 more").doesNotContain("+ line 40\n")
    }
}
