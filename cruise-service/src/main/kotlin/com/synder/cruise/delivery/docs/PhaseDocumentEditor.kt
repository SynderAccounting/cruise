package com.synder.cruise.delivery.docs

import com.synder.cruise.audit.AuditNote
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.config.GitHubOrgName
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.PhaseDocuments
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.external.service.ExternalAgentDispatchService
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.delivery.service.AgentSessionManager
import com.synder.cruise.delivery.service.GitExecutor
import com.synder.cruise.delivery.service.PhaseStarts
import com.synder.cruise.delivery.service.RepoLocks
import com.synder.cruise.delivery.service.SessionWorkspaceManager
import com.synder.cruise.delivery.service.TaskGitHubIdentityService
import com.synder.cruise.delivery.service.TaskLog
import com.synder.cruise.integration.github.GitHubClient
import com.synder.cruise.shared.exception.NotFoundException
import com.synder.cruise.shared.files.AgentFiles
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Component
import org.springframework.web.server.ResponseStatusException

/**
 * A person's edit of the document of the phase a task waits to have approved — a line or two, without a session —
 * written everywhere the document lives, so the next phase, an agent's work order and the pull request read one text:
 * the branch on GitHub when the document is there (one commit through the API under the task owner's identity, the
 * portal's working copy brought up to it after), else the working copy (replaced in one step, and committed locally on
 * the task's branch when git tracks the file), then the store. Each step skips a target that already holds the text, so
 * a Save retried after a partial failure finishes the rest without a second commit — while a selected content store is
 * written every time, so a Save keeps failing until that store has the text. With several content stores selected, the
 * store's own redundancy rule decides: one of them taking the copy is enough, so an S3 outage with the local disk selected
 * too is not caught here. The task log gets a change once, from the save that first puts it somewhere. A task's edits are
 * taken one at a time, a Save waiting a few seconds at most for the one before it.
 */
@Component
class PhaseDocumentEditor(
    private val tasks: DeliveryTaskRepository,
    private val sessions: AgentSessionManager,
    private val starts: PhaseStarts,
    private val externalAgentDispatchService: ExternalAgentDispatchService,
    private val reader: PhaseDocumentReader,
    private val store: PhaseDocumentStore,
    private val targets: DocumentStorageTargets,
    private val workspace: SessionWorkspaceManager,
    private val git: GitExecutor,
    private val gitHub: GitHubClient,
    private val taskGitHubIdentityService: TaskGitHubIdentityService,
    private val settings: DeliverySettingsResolver,
    private val taskLog: TaskLog,
) {
    /**
     * One edit of a task at a time, so the base check and the writes it guards never interleave with another person's —
     * the portal runs as one instance. A lock rather than a monitor, so that a Save waits for the one before it a bounded
     * time.
     */
    private val editLocks = ConcurrentHashMap<UUID, ReentrantLock>()

    /** What one step found or did with the edit's text. */
    private enum class Landing { NOT_THERE, ALREADY, WROTE }

    /** Writes [content] as [phase]'s document of [repo] in task [taskId], for [by] — who opened the text hashing to [base]. */
    fun edit(
        taskId: UUID,
        phase: DeliveryPhase,
        repo: String,
        content: String,
        base: String,
        by: String,
    ): DocumentEditOutcome {
        require(content.isNotBlank()) { "A document cannot be empty" }
        require(content.length <= MAX_CHARS) { "A document is $MAX_CHARS characters at most — this one is ${content.length}" }
        val lock = editLocks.computeIfAbsent(taskId) { ReentrantLock() }
        if (!lock.tryLock(EDIT_WAIT_SECONDS, TimeUnit.SECONDS)) {
            val key = tasks.findById(taskId).map { it.issueKey }.orElse("$taskId")
            throw IllegalStateException("Another edit of $key is being saved — try again in a moment")
        }
        return try {
            editHeld(taskId, phase, repo, content, base, by)
        } finally {
            lock.unlock()
        }
    }

    /** [edit] with the task's lock held: the checks, then the steps. */
    private fun editHeld(
        taskId: UUID,
        phase: DeliveryPhase,
        repo: String,
        content: String,
        base: String,
        by: String,
    ): DocumentEditOutcome {
        val task = tasks.findById(taskId).orElseThrow { NotFoundException("No task $taskId") }
        val fileName = PhaseDocuments.of(phase) ?: throw NotFoundException("$phase has no document")
        check(task.phase == phase && task.phaseStatus == PhaseStatus.WAITING_APPROVAL) {
            "Only the document of the phase waiting for approval can be edited — ${task.issueKey} is in ${task.phase}, ${task.phaseStatus}"
        }
        check(!starts.isPreparing(taskId)) { "A start of ${task.issueKey} is being prepared — edit the document once it has run" }
        check(!sessions.isBusy(taskId)) { "A session is working on ${task.issueKey} — edit the document once it is over" }
        check(
            !externalAgentDispatchService.hasActiveExternal(taskId),
        ) { "An agent's run on ${task.issueKey} is open — edit the document once it is over" }
        val target = task.repoTargets.find { it.repo == repo } ?: throw NotFoundException("${task.issueKey} has no repository $repo")
        val current =
            reader.read(task.issueKey, repo, target.branch, listOf(fileName))[fileName]
                ?: throw NotFoundException("${task.issueKey} has no $fileName for $repo")
        // A save of the text readers already find overwrites nobody's, so it needs no base: its steps complete what an earlier
        // save left undone (a retry) or find the text in place (a second person saving the same). Having changed nothing, it
        // has nothing to log.
        val alreadyCurrent = current == content
        if (!alreadyCurrent) {
            check(DocumentHash.of(current) == base) {
                "${task.issueKey}: $fileName changed since you opened it — copy your text, open it again and paste what you still need"
            }
        }
        val note = if (alreadyCurrent) null else editNote(fileName, repo, by, current, content)
        val outcome = writeEverywhere(taskId, task, target, fileName, current, content, by, note)
        // What the audit row says: the controller's response cannot name the task, and the aspect takes this note from the
        // request thread on the way out.
        AuditNote.set("${task.issueKey}: $fileName ($repo) edited — ${outcome.writtenTo.joinToString().ifEmpty { "nothing changed" }}")
        return outcome
    }

    /**
     * The steps in order, each skipping a target that already holds the text, and the targets that hold it after, with the
     * warnings for the person. [note] — the account of a change, null for a save that changes nothing — goes into the log
     * at the step that first puts the text anywhere, before the steps after it can fail; where an earlier step found the
     * text already there, the save that put it there gave the note.
     */
    private fun writeEverywhere(
        taskId: UUID,
        task: DeliveryTask,
        target: DeliveryRepoTarget,
        fileName: String,
        current: String,
        content: String,
        by: String,
        note: String?,
    ): DocumentEditOutcome {
        val holding = mutableListOf<String>()
        val warnings = mutableListOf<String>()
        var unlogged = note

        fun land(
            where: String,
            landing: Landing,
        ): Landing {
            val pending = unlogged.takeIf { holding.isEmpty() }
            if (landing != Landing.NOT_THERE) holding += where
            if (landing == Landing.WROTE && pending != null) {
                taskLog.append(task, pending)
                unlogged = null
            }
            return landing
        }
        taskGitHubIdentityService.onBehalfOfOwner(task) {
            val onOrigin = branchText(task, target, fileName)
            val branch = land(GITHUB, writeBranch(task, target, fileName, onOrigin, content, by))
            if (branch == Landing.WROTE && onOrigin != current) {
                taskLog.append(
                    task,
                    "\n--- the branch had a $fileName (${target.repo}) other than the one $by opened — it was replaced; " +
                        "the earlier text is in the branch's history ---\n",
                )
            }
            if (branch != Landing.NOT_THERE) {
                catchUpWorkingCopy(taskId, task, target, fileName, content)?.let { warnings += it }
            } else {
                land(WORKING_COPY, writeWorkingCopy(task, target, fileName, content, by))
            }
        }
        land(STORE, writeStore(task, target.repo, fileName, content, holding.toList(), changes = note != null))
        return DocumentEditOutcome(holding, warnings)
    }

    /** The branch's copy on origin, read with the portal's token: null when GitHub is not a target or the branch has none. */
    private fun branchText(
        task: DeliveryTask,
        target: DeliveryRepoTarget,
        fileName: String,
    ): String? {
        if (!targets.git()) return null
        val path = "docs/${task.issueKey}/$fileName"
        // Read before the call: a GitHub organization that is not set is a 409 saying so, not GitHub failing (502).
        val org = org()
        return try {
            TaskGitHubIdentityService.asPortal { gitHub.findFileContent(org, target.repo, path, target.branch) }
        } catch (e: Exception) {
            throw ResponseStatusException(
                HttpStatus.BAD_GATEWAY,
                "GitHub could not be read for $path on ${target.repo}@${target.branch}: ${e.message}",
                e,
            )
        }
    }

    /** The branch's copy, where the branch on origin has the document ([onOrigin]): one commit through the API. */
    private fun writeBranch(
        task: DeliveryTask,
        target: DeliveryRepoTarget,
        fileName: String,
        onOrigin: String?,
        content: String,
        by: String,
    ): Landing {
        if (onOrigin == null) return Landing.NOT_THERE
        if (onOrigin == content) return Landing.ALREADY
        val path = "docs/${task.issueKey}/$fileName"
        try {
            gitHub.putFileContent(org(), target.repo, path, target.branch, content, message(task, fileName, by))
        } catch (e: Exception) {
            throw ResponseStatusException(HttpStatus.BAD_GATEWAY, "GitHub did not take $path on ${target.repo}@${target.branch}: ${e.message}", e)
        }
        return Landing.WROTE
    }

    private fun org() = GitHubOrgName.require(settings)

    /**
     * The portal's working copy brought up to the branch's text — after the commit the API made, or on a retry that finds
     * the branch had it already, an earlier fetch having failed — under the portal's own token, a fetch being a read; and
     * the log told, with the reason, when that copy still holds other text, and the person warned by what this returns
     * (null when the copy holds the text, or there is none): the tab reads the working copy before the branch, so it may
     * show the old text. A session or a start that took the task in the meantime prepared its copy before the commit, and
     * that copy is not this edit's to move under it: it is left as it is, and only the note and the warning are given.
     */
    private fun catchUpWorkingCopy(
        taskId: UUID,
        task: DeliveryTask,
        target: DeliveryRepoTarget,
        fileName: String,
        content: String,
    ): String? {
        val taken = sessions.isBusy(taskId) || starts.isPreparing(taskId)
        val caughtUp = if (taken) null else TaskGitHubIdentityService.asPortal { workspace.catchUpWithOrigin(target.repo, target.branch) }
        val dir = workspace.sessionDirOrNull(target.repo, target.branch)
        val copy = dir?.let { AgentFiles.readText(File(it, "docs/${task.issueKey}/$fileName"), it) }
        if (copy == null || copy == content) return null
        val why =
            when {
                taken -> "a session is working in it"
                caughtUp == SessionWorkspaceManager.CatchUp.DIVERGED -> "it has moved on from origin"
                else -> "its fetch did not bring the commit"
            }
        taskLog.append(
            task,
            "\n--- the portal's working copy of ${target.repo} did not take the edit ($why): " +
                "it keeps the old $fileName until it is brought back to origin ---\n",
        )
        return "The portal's working copy of ${target.repo} still has the old $fileName ($why) — " +
            "the tab may show the old text until it catches up."
    }

    /**
     * The working copy's file, when the session left one: replaced in one step, and committed locally when git tracks it.
     * The replacement is staged in the directory above the copy — on its file system, but outside the repository, so a
     * write cut short leaves nothing a `git add docs/{key}/` could commit. A file already saying the text is left as it is.
     * A tracked copy is touched only on the task's branch — a copy on another one would take the commit onto somebody else's
     * branch — and is otherwise left alone, the edit going to the store instead. A write or a commit that fails puts the file back as it was, and the answer says where it stands.
     */
    private fun writeWorkingCopy(
        task: DeliveryTask,
        target: DeliveryRepoTarget,
        fileName: String,
        content: String,
        by: String,
    ): Landing {
        val dir = workspace.sessionDirOrNull(target.repo, target.branch) ?: return Landing.NOT_THERE
        val path = "docs/${task.issueKey}/$fileName"
        val file = File(dir, path)
        // A file of the working copy's, reached through no link a session left (AgentFiles).
        if (!AgentFiles.isFile(file, dir)) return Landing.NOT_THERE
        val staging = dir.absoluteFile.parentFile
        return RepoLocks.withLock(workspace.mainCloneOf(target.repo)) {
            val tracked = git.run(dir, listOf("ls-files", "--error-unmatch", "--", path)).ok
            if (tracked) {
                val head = git.run(dir, listOf("rev-parse", "--abbrev-ref", "HEAD"))
                if (!head.ok || head.output.trim() != target.branch) return@withLock Landing.NOT_THERE
            }
            val previous = AgentFiles.readText(file, dir) ?: return@withLock Landing.NOT_THERE
            if (previous == content) return@withLock Landing.ALREADY
            try {
                SessionWorkspaceManager.replaceAtomically(file, content, staging, root = dir)
            } catch (e: Exception) {
                throw ResponseStatusException(
                    HttpStatus.INTERNAL_SERVER_ERROR,
                    "$path in the working copy of ${target.repo} could not be written (${e.message}) — ${putBack(file, previous, staging, dir)}",
                    e,
                )
            }
            if (tracked && !git.run(dir, listOf("diff", "--quiet", "HEAD", "--", path)).ok) {
                val commit =
                    git.run(
                        dir,
                        TaskGitHubIdentityService.gitIdentityFlags().toList() + listOf("commit", "-m", message(task, fileName, by), "--", path),
                    )
                if (!commit.ok) {
                    throw ResponseStatusException(
                        HttpStatus.INTERNAL_SERVER_ERROR,
                        "git did not commit $path in ${target.repo} (${commit.output.take(200)}) — ${putBack(file, previous, staging, dir)}",
                    )
                }
            }
            Landing.WROTE
        }
    }

    /** After a failed write or commit: [previous] put back in [file] if it no longer says it, and where the file stands. */
    private fun putBack(
        file: File,
        previous: String,
        staging: File,
        dir: File,
    ): String {
        if (AgentFiles.readText(file, dir) == previous) return "the file is as it was"
        return runCatching { SessionWorkspaceManager.replaceAtomically(file, previous, staging, root = dir) }
            .fold({ "the file was put back as it was" }, { "putting the file back failed too (${it.message}), so it may hold the edit" })
    }

    /**
     * The store's copy. A selected content store is written every time: a copy of the same text costs one request, while
     * asking whether it holds the text would take a listing the router answers without a store that is down — and readers
     * ask the store first, so a copy it misses is one they would read stale once it is back. With several content stores
     * selected, the store's own redundancy rule decides — one of them taking the copy is enough — so an S3 outage with the
     * local disk selected too is not caught here: the save passes on the local copy, and S3 keeps the old text until it is
     * written again. With none selected, the store is the portal's own copy, whose listing can be trusted: rewritten where
     * it holds the document, and otherwise written only for a change ([changes]) that landed nowhere else ([elsewhere]
     * empty), so the edit is never dropped. Any failure fails the save, naming where the text already is.
     */
    private fun writeStore(
        task: DeliveryTask,
        repo: String,
        fileName: String,
        content: String,
        elsewhere: List<String>,
        changes: Boolean,
    ): Landing {
        try {
            if (targets.anyContentStore()) {
                store.saveOwnCopy(task.issueKey, repo, fileName, content)
                return Landing.WROTE
            }
            val held = fileName in store.list(task.issueKey, repo)
            if (held && store.read(task.issueKey, repo, fileName) == content) return Landing.ALREADY
            val fallback = changes && elsewhere.isEmpty()
            if (!held && !fallback) return Landing.NOT_THERE
            store.saveOwnCopy(task.issueKey, repo, fileName, content)
            return Landing.WROTE
        } catch (e: Exception) {
            throw ResponseStatusException(
                HttpStatus.BAD_GATEWAY,
                if (elsewhere.isEmpty()) {
                    "nothing was saved: the store did not take $fileName (${e.message})"
                } else {
                    "$fileName was saved to ${elsewhere.joinToString()}, but the store did not take it (${e.message}) — save again to finish"
                },
                e,
            )
        }
    }

    private fun message(
        task: DeliveryTask,
        fileName: String,
        by: String,
    ) = "${task.issueKey}: $fileName edited in Cruise by $by"

    /**
     * The task log's account of an edit: who, and the changed block — the lines from the first to the last that differ,
     * removed then added, [MAX_NOTE_LINES] at most. Its heading's counts are the block's (`+added -removed` lines of it), not
     * a line-by-line diff: an edit at both ends of a document counts every line between them.
     */
    internal fun editNote(
        fileName: String,
        repo: String,
        by: String,
        before: String,
        after: String,
    ): String {
        val old = before.lines()
        val new = after.lines()
        var head = 0
        while (head < old.size && head < new.size && old[head] == new[head]) head++
        var tail = 0
        while (tail < old.size - head && tail < new.size - head && old[old.size - 1 - tail] == new[new.size - 1 - tail]) tail++
        val removed = old.subList(head, old.size - tail)
        val added = new.subList(head, new.size - tail)
        val changed = removed.map { "- $it" } + added.map { "+ $it" }
        return buildString {
            append("\n--- $fileName ($repo) edited by $by: +${added.size} -${removed.size} ---\n")
            changed.take(MAX_NOTE_LINES).forEach { append(it).append('\n') }
            if (changed.size > MAX_NOTE_LINES) append("… ${changed.size - MAX_NOTE_LINES} more\n")
        }
    }

    companion object {
        /**
         * The longest text an edit takes. A request body over 1 MB is refused by the proxy in front of the API (nginx, at
         * its default `client_max_body_size`); 200 000 characters stay under it in any encoding — 600 000 bytes at most
         * in UTF-8.
         */
        const val MAX_CHARS = 200_000
        const val MAX_NOTE_LINES = 40

        /** How long a Save waits for the one before it on the same task. */
        const val EDIT_WAIT_SECONDS = 10L
        const val GITHUB = "GitHub"
        const val WORKING_COPY = "working copy"
        const val STORE = "store"
    }
}
