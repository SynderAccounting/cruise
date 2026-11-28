package com.synder.cruise.sources.collector

import com.fasterxml.jackson.databind.JsonNode
import com.synder.cruise.configuration.PortalLinks
import com.synder.cruise.delivery.config.BaseBranch
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.config.GitHubOrgName
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.github.GitHubTaskIssue
import com.synder.cruise.delivery.service.DeliveryBotComment
import com.synder.cruise.integration.github.GitHubClient
import com.synder.cruise.integration.jira.JiraClient
import com.synder.cruise.sources.AttachmentLimits
import com.synder.cruise.sources.SourceSettings
import com.synder.cruise.sources.collector.domain.SnapshotStatus
import com.synder.cruise.sources.collector.domain.SourceItemKind
import com.synder.cruise.sources.collector.domain.SourceSnapshot
import com.synder.cruise.sources.collector.repository.SourceItemRepository
import com.synder.cruise.sources.render.SnapshotIndexMarkdown
import com.synder.cruise.sources.render.TicketAttachment
import com.synder.cruise.sources.render.TicketHeader
import com.synder.cruise.sources.render.TicketMarkdown
import com.synder.cruise.sources.render.TicketRepo
import com.synder.cruise.sources.render.TicketTask
import java.nio.file.Path
import java.time.Instant
import mu.KotlinLogging
import org.springframework.stereotype.Component

private val logger = KotlinLogging.logger {}

/**
 * One collection of a task's sources into its snapshot folder — what the analyst agent's intake did, in Cruise: the
 * whole Jira issue, every comment, the web links, the parent, every attachment up to the limits, ticket.md, the commit
 * each repository's base branch is on, what the ticket links to (other issues, Figma designs), and `sources/index.md`. The issue itself must be read —
 * otherwise the snapshot is
 * FAILED and holds nothing; every other part may fail on its own, and is then named in ticket.md and on its item.
 *
 * Read-only: nothing here writes to Jira, GitHub or anywhere but the snapshot's folder and its rows.
 */
@Component
class SnapshotCollection(
    private val jira: JiraClient,
    private val gitHub: GitHubClient,
    private val folder: SnapshotFolder,
    private val sources: SourceSettings,
    private val settings: DeliverySettingsResolver,
    private val items: SourceItemRepository,
    private val kinds: SourceKinds,
    private val portalLinks: PortalLinks,
    /** A GitHub task's issue. Null only in tests that build the collector by hand: a GitHub task is collected as a Cruise one. */
    private val gitHubTaskIssue: GitHubTaskIssue? = null,
) {
    fun run(
        snapshot: SourceSnapshot,
        task: DeliveryTask,
    ): CollectionOutcome {
        val config = sources.collector()
        val key = task.issueKey
        val dir = folder.fresh(key, snapshot.number)
        val recorder = SnapshotRecorder(snapshot.id!!, items)
        if (task.inGitHub && gitHubTaskIssue != null) return inGitHub(snapshot, task, dir, recorder, gitHubTaskIssue)
        if (!task.inJira) return inCruise(snapshot, task, dir, recorder)

        val issue =
            try {
                jira.issueDocument(key)
            } catch (e: Exception) {
                logger.warn { "sources: $key could not be read from Jira for snapshot ${snapshot.number}: ${e.message}" }
                return CollectionOutcome(SnapshotStatus.FAILED, "Jira could not be read: ${e.message}", null)
            }
        val fields = issue.path("fields")
        val summary = fields.path("summary").asText(task.summary.orEmpty())
        recorder.loaded("jira:$key", SourceItemKind.JIRA_ISSUE, "$key — $summary", "${jira.browseBaseUrl()}/$key", TICKET, "the task")

        val comments = optional("Comments", recorder) { jira.allCommentDocuments(key) } ?: fields.path("comment").path("comments").toList()
        val webLinks = optional("Web links", recorder) { jira.remoteLinkDocuments(key) }.orEmpty()
        val parent =
            fields.path("parent").path("key").textValue()?.let { parentKey ->
                optional("Parent $parentKey", recorder) { jira.issueDocument(parentKey, PARENT_FIELDS, withNames = false) }
            }
        val attachments = attachments(fields, dir, config.jira.attachments, recorder)

        val header = TicketHeader(snapshot.number, Instant.now(), jira.browseBaseUrl(), portalLinks.taskUrl(portalLinks.projectAddress(), key))
        val ticket = TicketMarkdown.fromJira(ticketTask(task), issue, comments, webLinks, parent, attachments, recorder.notes, header)
        folder.writeText(dir, TICKET, ticket)

        repositories(task, recorder)
        preload(ticket, key, dir, recorder)

        folder.writeText(dir, INDEX, SnapshotIndexMarkdown.render(key, snapshot.number, recorder.all))
        return CollectionOutcome(if (recorder.partial) SnapshotStatus.PARTIAL else SnapshotStatus.READY, null, jira.updatedOf(issue))
    }

    /**
     * The snapshot of a task made in Cruise: ticket.md from its own text, then its repositories and whatever the
     * text links to, as a Jira ticket's. Nothing here can go stale on the task's behalf — there is no issue to change under
     * it — so no Jira time is recorded.
     */
    private fun inCruise(
        snapshot: SourceSnapshot,
        task: DeliveryTask,
        dir: Path,
        recorder: SnapshotRecorder,
    ): CollectionOutcome {
        val key = task.issueKey
        recorder.loaded(
            "cruise:$key",
            SourceItemKind.CRUISE_TASK,
            "$key — ${task.summary.orEmpty()}",
            portalLinks.taskUrl(portalLinks.projectAddress(), key),
            TICKET,
            "the task",
        )
        val header = TicketHeader(snapshot.number, Instant.now(), "", portalLinks.taskUrl(portalLinks.projectAddress(), key))
        val ticket = TicketMarkdown.fromCruise(ticketTask(task), task.issueType, task.description, recorder.notes, header)
        folder.writeText(dir, TICKET, ticket)
        repositories(task, recorder)
        preload(ticket, key, dir, recorder)
        folder.writeText(dir, INDEX, SnapshotIndexMarkdown.render(key, snapshot.number, recorder.all))
        return CollectionOutcome(if (recorder.partial) SnapshotStatus.PARTIAL else SnapshotStatus.READY, null, null)
    }

    /**
     * A GitHub task: ticket.md from its issue, read live — its text and the comments people wrote, the portal's
     * own left out — then its repositories and what the issue links to, as for any ticket. An issue that cannot be read is a
     * note, and the ticket is the title alone.
     */
    private fun inGitHub(
        snapshot: SourceSnapshot,
        task: DeliveryTask,
        dir: Path,
        recorder: SnapshotRecorder,
        reader: GitHubTaskIssue,
    ): CollectionOutcome {
        val key = task.issueKey
        val read = reader.read(task)
        val ref = read.ref?.toString() ?: key
        read.problem?.let { recorder.note("GitHub issue: $it") }
        recorder.loaded("github:$ref", SourceItemKind.GITHUB_ISSUE, "$ref — ${task.summary.orEmpty()}", read.url, TICKET, "the issue")
        val comments =
            read.comments
                .filterNot { it.body.trimStart().startsWith(DeliveryBotComment.MARKER) }
                .map { TicketMarkdown.GitHubIssueText.Comment(it.user, it.createdAt, it.body) }
        val text = TicketMarkdown.GitHubIssueText(ref, read.url, read.issue?.labels.orEmpty(), read.issue?.body, comments)
        val header = TicketHeader(snapshot.number, Instant.now(), "", portalLinks.taskUrl(portalLinks.projectAddress(), key))
        val ticket = TicketMarkdown.fromGitHub(ticketTask(task), task.issueType, text, recorder.notes, header)
        folder.writeText(dir, TICKET, ticket)
        repositories(task, recorder)
        preload(ticket, key, dir, recorder)
        folder.writeText(dir, INDEX, SnapshotIndexMarkdown.render(key, snapshot.number, recorder.all))
        return CollectionOutcome(if (recorder.partial) SnapshotStatus.PARTIAL else SnapshotStatus.READY, null, null)
    }

    /**
     * What the ticket links to — other Jira issues, Figma designs, and whatever else a connector that is on recognises —
     * found by the link rules ([SourceKinds]) and loaded up to the collector's limit of each kind; past it a link is
     * named, not tried. A link that fails to load is named with the reason.
     */
    private fun preload(
        ticket: String,
        key: String,
        dir: Path,
        recorder: SnapshotRecorder,
    ) {
        val links =
            try {
                TicketLinks.find(ticket, key, kinds.matcher(key))
            } catch (e: Exception) {
                // The ticket itself is in the snapshot: what it links to not being read is a gap, not a failed snapshot.
                recorder.note("The links in the ticket could not be read (${e.message})")
                return
            }
        val taken = mutableMapOf<String, Int>()
        val along = mutableListOf<TicketLink>()
        for (link in links) {
            if (take(link, "linked from the ticket (${link.where})", key, dir, recorder, taken)) along += kinds.alongside(link)
        }
        // What comes with them — the log lines of what a link names — after every link, so it never takes a link's place.
        for (link in along) take(link, "the lines of a source the ticket links to (${link.where})", key, dir, recorder, taken)
    }

    /** Loads [link] when its kind's limit has room; answers whether it was tried. What fails is named with the reason. */
    private fun take(
        link: TicketLink,
        reason: String,
        key: String,
        dir: Path,
        recorder: SnapshotRecorder,
        taken: MutableMap<String, Int>,
    ): Boolean {
        // A source another one followed — the organization of a sync — is already in.
        if (recorder.known(link.sourceId)) return false
        val limit = kinds.preloadLimit(link)
        val count = taken.merge(link.kind, 1, Int::plus) ?: 1
        if (count > limit) {
            val problem = "not tried: the collector loads the first $limit such links"
            recorder.notLoaded(link.sourceId, kinds.itemKind(link), link.ref, link.ref, reason, problem)
            return false
        }
        try {
            kinds.load(link, reason, dir, recorder)
        } catch (e: Exception) {
            logger.warn { "sources: ${link.sourceId} linked from $key could not be loaded: ${e.message}" }
            recorder.notLoaded(link.sourceId, kinds.itemKind(link), link.ref, link.ref, reason, "not loaded: ${e.message}")
        }
        return true
    }

    /** Every attachment, in Jira's order, up to the collector's limits — each streamed to `attachments/`. */
    private fun attachments(
        fields: JsonNode,
        dir: Path,
        limits: AttachmentLimits,
        recorder: SnapshotRecorder,
    ): List<TicketAttachment> {
        val used = mutableSetOf<String>()
        return fields.path("attachment").mapIndexed { index, meta ->
            val id = meta.path("id").asText("$index")
            val filename = meta.path("filename").asText("attachment-$id")
            val sourceId = "jira-attachment:$id"
            val content = meta.path("content").textValue()
            val refused =
                when {
                    index >= limits.maxCount -> "not taken: the collector takes the first ${limits.maxCount} attachments"
                    meta.path("size").asLong() > limits.maxBytes -> "skipped: over ${size(limits.maxBytes)}"
                    content == null -> "not downloaded: Jira gave no link to its content"
                    else -> null
                }
            if (refused != null) return@mapIndexed notLoaded(meta, sourceId, filename, refused, recorder)
            val name = SnapshotFolder.safeName(filename, "attachment-$id").let { if (used.add(it)) it else "$id-$it".also(used::add) }
            val relative = "$ATTACHMENTS/$name"
            try {
                val bytes = jira.streamAttachment(content!!) { input -> folder.copy(dir, relative, input, limits.maxBytes) }
                recorder.loaded(sourceId, SourceItemKind.JIRA_ATTACHMENT, filename, filename, relative, ATTACHED, sizeBytes = bytes)
                TicketAttachment(meta, relative, null)
            } catch (e: TooLarge) {
                notLoaded(meta, sourceId, filename, "skipped: over ${size(e.limit)}", recorder)
            } catch (e: Exception) {
                logger.warn { "sources: attachment $sourceId ($filename) not downloaded: ${e.message}" }
                notLoaded(meta, sourceId, filename, "not downloaded: ${e.message}", recorder)
            }
        }
    }

    private fun notLoaded(
        meta: JsonNode,
        sourceId: String,
        filename: String,
        problem: String,
        recorder: SnapshotRecorder,
    ): TicketAttachment {
        recorder.notLoaded(sourceId, SourceItemKind.JIRA_ATTACHMENT, filename, filename, ATTACHED, problem)
        recorder.note("Attachment $filename: $problem")
        return TicketAttachment(meta, null, problem)
    }

    /** The commit each repository's base branch is on now — what the phases will read the code at. */
    private fun repositories(
        task: DeliveryTask,
        recorder: SnapshotRecorder,
    ) {
        val org = GitHubOrgName.of(settings) ?: ""
        val base = BaseBranch.of(settings)
        for (target in task.repoTargets) {
            val sourceId = "repository:${target.repo}"
            val title = if (base == null) target.repo else "${target.repo} @ $base"
            val ref = "$org/${target.repo}"
            if (org.isEmpty()) {
                recorder.notLoaded(sourceId, SourceItemKind.REPOSITORY, title, ref, REPOSITORY, "delivery.github-org is not set")
                continue
            }
            if (base == null) {
                recorder.notLoaded(sourceId, SourceItemKind.REPOSITORY, title, ref, REPOSITORY, "delivery.base-branch is not set")
                continue
            }
            try {
                val sha = gitHub.getBranchSha(org, target.repo, base)
                recorder.loaded(sourceId, SourceItemKind.REPOSITORY, title, ref, null, REPOSITORY, revision = sha)
            } catch (e: Exception) {
                recorder.notLoaded(sourceId, SourceItemKind.REPOSITORY, title, ref, REPOSITORY, "the $base commit could not be read: ${e.message}")
            }
        }
    }

    private fun ticketTask(task: DeliveryTask) =
        TicketTask(
            issueKey = task.issueKey,
            summary = task.summary,
            owner = task.operatorEmail ?: task.assigneeEmail,
            repos = task.repoTargets.map { TicketRepo(it.repo, it.branch, BaseBranch.of(settings)) },
        )

    /** A part the snapshot can do without: its failure is a note, and the collection goes on. */
    private fun <T> optional(
        what: String,
        recorder: SnapshotRecorder,
        read: () -> T,
    ): T? =
        try {
            read()
        } catch (e: Exception) {
            recorder.note("$what: could not be read (${e.message})")
            null
        }

    private fun size(bytes: Long): String = if (bytes % MIB == 0L) "${bytes / MIB} MB" else "$bytes bytes"

    companion object {
        const val TICKET = "ticket.md"
        const val INDEX = "sources/index.md"
        const val ATTACHMENTS = "attachments"
        const val ATTACHED = "attached to the issue"
        const val REPOSITORY = "a repository of the task"

        /** What a parent is read with: enough to say what the task is part of. */
        private const val PARENT_FIELDS = "summary,status,issuetype,description"
        private const val MIB = 1024L * 1024L
    }
}
