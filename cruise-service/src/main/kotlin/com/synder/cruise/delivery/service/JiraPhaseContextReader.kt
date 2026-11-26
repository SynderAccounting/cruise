package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.github.GitHubTaskIssue
import com.synder.cruise.integration.jira.JiraClient
import com.synder.cruise.integration.jira.JiraComment
import com.synder.cruise.integration.jira.JiraRemoteLink
import com.synder.cruise.sources.SourceSettings
import java.time.Instant
import mu.KotlinLogging
import org.springframework.stereotype.Component

private val logger = KotlinLogging.logger {}

/**
 * Assembles what a phase gets to know about its Jira issue: the ticket body, its discussion, its image
 * attachments on disk, and — deliberately — a plain statement of what could and could not be read.
 *
 * That last part is the point. The agent has no access to Jira of its own (no MCP server, no credentials in
 * its environment), so everything it can ever know about the ticket is what this class hands it. Before, a
 * phase that had read nothing looked exactly like a phase that had read the whole ticket, and the agent filled
 * the gap by guessing — reporting on attachments it was never given.
 */
@Component
class JiraPhaseContextReader(
    private val jiraClient: JiraClient,
    private val jiraImageStore: JiraImageStore,
    private val figmaDesignReader: FigmaDesignReader,
    private val deliverySettingsResolver: DeliverySettingsResolver,
    private val sources: SourceSettings,
    /** A GitHub task's issue. Null only in tests that build the reader by hand: a GitHub task reads as its own text. */
    private val gitHubTaskIssue: GitHubTaskIssue? = null,
) {
    /**
     * Jira context for [task]'s current phase, or null for a phase whose prompt renders no Jira block (there
     * is nothing to spend a request or a download on).
     */
    fun read(task: DeliveryTask): JiraContext? {
        if (!PhasePromptBuilder.usesJiraContext(task.phase)) return null
        if (!task.inJira) return ownContext(task)
        return readIssue(task.issueKey, issueTypeFallback = task.issueType, withAttachments = true)
    }

    /**
     * [read] for the Prompts page's preview of [task]'s phase: the same excerpt, without downloading the ticket's files and
     * the designs it links to — a preview must not fill the scratch directory, nor spend Figma's limits, for a prompt
     * nobody starts. Null for a phase whose prompt renders no Jira block, as [read].
     */
    fun readForPreview(task: DeliveryTask): JiraContext? {
        if (!PhasePromptBuilder.usesJiraContext(task.phase)) return null
        if (!task.inJira) return ownContext(task)
        return readIssue(task.issueKey, issueTypeFallback = task.issueType, withAttachments = false)
    }

    /**
     * What a task made in Cruise gives a phase: its own title (rendered above this) and text — there is no Jira
     * issue, so no comments, attachments, mapped fields or linked designs, and the notes say so, as they say what Jira could
     * not give. The text is cut as a Jira description is ([MAX_DESCRIPTION_CHARS]); the addresses in it are listed for the
     * agent to open, as a Jira description's are.
     */
    fun inCruise(task: DeliveryTask): JiraContext {
        val notes = mutableListOf<String>()
        val description = cutDescription(task.description, notes)
        notes += IN_CRUISE_NOTE
        return JiraContext(
            description = description,
            acceptanceCriteria = null,
            issueType = task.issueType,
            affectedProducts = null,
            priority = null,
            customSections = descriptionLinkSection(description, notes),
            sourceNotes = notes,
        )
    }

    /**
     * What a task with no Jira issue gives what reads it — a phase, a chat, a review session's boundary: a GitHub task its
     * issue, read live ([inGitHub]); a task made in Cruise its own text ([inCruise]).
     */
    fun ownContext(task: DeliveryTask): JiraContext =
        if (task.inGitHub &&
            gitHubTaskIssue != null
        ) {
            inGitHub(task, gitHubTaskIssue)
        } else {
            inCruise(task)
        }

    /**
     * What a GitHub task gives a phase: its issue's text and the comments people wrote under it, read live, the
     * portal's own comments left out — cut and listed as a Jira ticket's are. No fields, attachments or linked designs: the
     * notes say so, and say when the issue could not be read at all.
     */
    private fun inGitHub(
        task: DeliveryTask,
        reader: GitHubTaskIssue,
    ): JiraContext {
        val read = reader.read(task)
        val notes = mutableListOf<String>()
        read.problem?.let { notes += "GitHub issue: NOT READ — $it. The title above is all there is." }
        val description = cutDescription(read.issue?.body, notes)
        val all =
            read.comments.map {
                JiraComment(
                    author = it.user,
                    created = runCatching { Instant.parse(it.createdAt) }.getOrNull(),
                    text = it.body,
                )
            }
        val human = all.filterNot { DeliveryBotComment.isBot(it) }.takeLast(MAX_GITHUB_COMMENTS)
        if (read.leftOut > 0) {
            notes += "Comments: ${read.leftOut} by people outside the repository's organization LEFT OUT — they are not the task's to steer."
        }
        if (read.issue != null) {
            notes +=
                when {
                    human.isEmpty() -> "Comments: NONE from people on the issue — the discussion adds nothing."
                    all.count { !DeliveryBotComment.isBot(it) } > MAX_GITHUB_COMMENTS ->
                        "Comments: the $MAX_GITHUB_COMMENTS most recent of ${all.size} read; older ones exist."
                    else -> "Comments: ${human.size} read, complete."
                }
        }
        val labels = read.issue?.labels.orEmpty()
        notes +=
            "Tracker: GITHUB — this task is GitHub issue ${read.ref ?: "(unknown)"}${read.url?.let { " ($it)" }.orEmpty()}, read live" +
            (if (labels.isEmpty()) "" else "; labels: ${labels.joinToString(", ")}") +
            ". It has no Jira issue: no fields, attachments or linked designs besides what the text names."
        return JiraContext(
            description = description,
            acceptanceCriteria = null,
            issueType = task.issueType,
            affectedProducts = null,
            priority = null,
            customSections = descriptionLinkSection(description, notes),
            comments = human,
            sourceNotes = notes,
        )
    }

    /** [text] as a description: the note says whether it is empty, cut at [MAX_DESCRIPTION_CHARS], or complete. */
    private fun cutDescription(
        text: String?,
        notes: MutableList<String>,
    ): String? {
        val body = text?.trim().orEmpty()
        return when {
            body.isEmpty() -> {
                notes += "Description: EMPTY — the task has no text, only the title above."
                null
            }
            body.length > MAX_DESCRIPTION_CHARS -> {
                notes += "Description: ${body.length} characters, TRUNCATED to the first $MAX_DESCRIPTION_CHARS below."
                body.take(MAX_DESCRIPTION_CHARS)
            }
            else -> {
                notes += "Description: ${body.length} characters, complete."
                body
            }
        }
    }

    /**
     * The same ticket for a chat: no phase gate — a chat can sit on any phase, REVIEW and QA
     * included — and no attachment download, because this runs on every turn and images nobody asked for
     * would cost megabytes per message.
     */
    fun readForChat(issueKey: String): JiraContext = readIssue(issueKey, issueTypeFallback = null, withAttachments = false)

    /**
     * The ticket as a BOUNDARY rather than as a briefing: what a session answering review comments is
     * allowed to change. Same read as a chat's — no phase gate (this runs on REVIEW, which no phase gate
     * admits) and no attachments, because nothing here is being implemented from a screenshot.
     *
     * A separate entry point rather than a reuse of [readForChat] at the call site: these two want the
     * same bytes for opposite reasons, and a future change to what a chat is given must not silently
     * redraw what a review session may touch.
     */
    fun readForScope(issueKey: String): JiraContext = readIssue(issueKey, issueTypeFallback = null, withAttachments = false)

    private fun readIssue(
        issueKey: String,
        issueTypeFallback: String?,
        withAttachments: Boolean,
    ): JiraContext {
        val issue =
            try {
                jiraClient.getIssue(issueKey)
            } catch (e: Exception) {
                logger.warn { "Failed to fetch Jira context for $issueKey: ${e.message}" }
                // Say it out loud rather than returning nothing: a phase running on the summary alone must not
                // be indistinguishable from one that read the whole ticket.
                return JiraContext(
                    description = null,
                    acceptanceCriteria = null,
                    issueType = issueTypeFallback,
                    affectedProducts = null,
                    priority = null,
                    sourceNotes = listOf("Jira could not be read at all (${e.message}) — only the summary above is known."),
                )
            }

        val notes = mutableListOf<String>()
        val body = issue.description?.trim().orEmpty()
        val description =
            when {
                body.isEmpty() -> {
                    notes += "Description: EMPTY in Jira — the ticket has no body, only the summary above."
                    null
                }
                body.length > MAX_DESCRIPTION_CHARS -> {
                    // The whole prompt is passed as one command-line argument, and the kernel caps a single
                    // argument at 128 KB — a pasted log dump in a description would otherwise fail the spawn.
                    notes += "Description: ${body.length} characters, TRUNCATED to the first $MAX_DESCRIPTION_CHARS below."
                    body.take(MAX_DESCRIPTION_CHARS)
                }
                else -> {
                    notes += "Description: ${body.length} characters, complete."
                    body
                }
            }

        // Built here rather than at the return, so the note about them lands beside the description's own.
        val descriptionLinks = descriptionLinkSection(description, notes)

        val customSections = readContextFields(issueKey, notes)
        val comments = readComments(issueKey, notes)

        val images =
            if (withAttachments) {
                jiraImageStore.sweepStale(ATTACHMENT_ROOT)
                jiraImageStore.download(issueKey, ATTACHMENT_ROOT, issueKey).also { notes += it.note() }
            } else {
                null
            }

        // Web links — Jira's remote issue links — sit beside Key details and Attachments, in a resource of
        // their own that the issue payload never mentions. A design is as often attached that way as
        // pasted into the body, so a reader that skips them reports a ticket with no design.
        val webLinks = readWebLinks(issueKey, notes)

        // The designs the ticket links to, fetched into the same directory as its attachments so that a
        // local session (files on disk) and an external agent (proxied URLs) both receive them through
        // machinery that already carries screenshots. Read from everywhere a link can hide: the body, the
        // discussion and the mapped fields — a mock-up is as often linked in a comment as written up.
        val designs =
            if (withAttachments) {
                figmaDesignReader
                    .read(
                        issueKey,
                        ATTACHMENT_ROOT,
                        description,
                        comments.joinToString("\n") { it.text },
                        customSections.joinToString("\n") { it.text },
                        webLinks.joinToString("\n") { "${it.title.orEmpty()} ${it.url}" },
                    ).also { notes += it.note }
            } else {
                null
            }

        return JiraContext(
            description = description,
            acceptanceCriteria = null,
            issueType = issue.issueType,
            affectedProducts = issue.affectedProducts.joinToString(", ").ifBlank { null },
            priority = null,
            customSections = descriptionLinks + customSections + webLinkSection(webLinks) + designSection(designs),
            attachmentPaths = (images?.paths ?: emptyList()) + (designs?.imagePaths ?: emptyList()),
            comments = comments,
            sourceNotes = notes,
        )
    }

    /**
     * The addresses the body points at, named as a section and handed to the agent to open.
     *
     * The portal fetches none of them — that is the point of the section. A URL in the middle of a
     * paragraph is decoration an agent reads past; the same URL under a heading that says whose job it is
     * to open it gets opened, and a public doc page linked from a ticket is usually where the requirement
     * actually is. Designs are excluded upstream: those the portal fetches itself, with its own token.
     */
    private fun descriptionLinkSection(
        description: String?,
        notes: MutableList<String>,
    ): List<JiraContextSection> {
        val links = DescriptionLinks.find(description)
        if (links.isEmpty()) return emptyList()
        val listed = links.take(MAX_DESCRIPTION_LINKS)
        notes +=
            if (links.size > listed.size) {
                // A body linking a hundred pages would spend the phase fetching them; say what was dropped.
                "Description links: ${links.size} found in the body, the first ${listed.size} listed below — the portal did not open them."
            } else {
                "Description links: ${listed.size} found in the body — the portal did not open them."
            }
        return listOf(
            JiraContextSection(
                // Keyed off the same constant the prompt builder tests for: the label is what makes the
                // phase's "open these before writing" block appear at all.
                label = PhasePromptBuilder.DESCRIPTION_LINKS_LABEL,
                text =
                    buildString {
                        appendLine(
                            "The body points at these and the portal did not read them. Fetch each one (WebFetch) and use what it says.",
                        )
                        appendLine(
                            "One that needs a login you do not have will fail — record that it could not be read, never guess what was behind it.",
                        )
                        append(listed.joinToString("\n") { "- $it" })
                    },
            ),
        )
    }

    /** The issue's Web links; a failure to read them is a note, never a failed phase. */
    private fun readWebLinks(
        issueKey: String,
        notes: MutableList<String>,
    ): List<JiraRemoteLink> =
        try {
            jiraClient.getRemoteLinks(issueKey).also {
                notes += if (it.isEmpty()) "Web links: none on the ticket." else "Web links: ${it.size} read."
            }
        } catch (e: Exception) {
            logger.warn { "jira-context: could not read web links for $issueKey: ${e.message}" }
            notes += "Web links: could not be read (Jira error) — unknown whether the ticket has any."
            emptyList()
        }

    /**
     * The Web links as a section of their own. An agent that is handed a design but not the specification
     * linked next to it is missing the same thing for the same reason.
     */
    private fun webLinkSection(links: List<JiraRemoteLink>): List<JiraContextSection> {
        if (links.isEmpty()) return emptyList()
        return listOf(
            JiraContextSection(
                label = "Web links",
                text = links.joinToString("\n") { "- ${it.title?.takeIf { t -> t.isNotBlank() } ?: "link"}: ${it.url}" },
            ),
        )
    }

    /**
     * The designs as one more context section, so every consumer that already renders those — the local
     * prompt, the agent work order — carries the mock-up with no further plumbing. Named for a reader:
     * what follows is a layer outline, and the pictures are among the attachments.
     */
    private fun designSection(designs: FigmaDesigns?): List<JiraContextSection> {
        val text = designs?.text ?: return emptyList()
        return listOf(JiraContextSection(label = "Design (Figma)", text = text))
    }

    /**
     * The extra fields a manager mapped in `delivery.jira-context-fields` (customfield id → prompt
     * heading). The issue view's other tabs are just fields, so this is how e.g. a "Technical details"
     * tab reaches the prompt at all. Read in the map's order, truncated like the description (the whole
     * prompt travels as one kernel-capped argument), and accounted for in the source notes whether
     * present, empty or unreadable — an agent must never mistake a missing field for an empty one.
     */
    private fun readContextFields(
        issueKey: String,
        notes: MutableList<String>,
    ): List<JiraContextSection> {
        val configured = deliverySettingsResolver.getStringMap(DeliverySettingKeys.JIRA_CONTEXT_FIELDS, emptyMap())
        if (configured.isEmpty()) return emptyList()
        val values =
            try {
                jiraClient.getContextFields(issueKey, configured.keys.toList())
            } catch (e: Exception) {
                logger.warn { "Failed to fetch extra Jira fields for $issueKey: ${e.message}" }
                notes += "Extra fields (${configured.values.joinToString(", ")}): could not be read (${e.message})."
                return emptyList()
            }
        return configured.entries.mapNotNull { (id, rawLabel) ->
            val label = rawLabel.trim().ifEmpty { id.trim() }
            val text = values[id.trim()].orEmpty()
            when {
                text.isEmpty() -> {
                    notes += "$label: EMPTY in Jira."
                    null
                }
                text.length > MAX_DESCRIPTION_CHARS -> {
                    notes += "$label: ${text.length} characters, TRUNCATED to the first $MAX_DESCRIPTION_CHARS."
                    JiraContextSection(label, text.take(MAX_DESCRIPTION_CHARS))
                }
                else -> {
                    notes += "$label: ${text.length} characters, complete."
                    JiraContextSection(label, text)
                }
            }
        }
    }

    /**
     * The ticket's discussion minus the portal's own bookkeeping comments. A failed read costs the phase its
     * comments, not its description — so it is caught here and, like everything else, said out loud.
     */
    private fun readComments(
        issueKey: String,
        notes: MutableList<String>,
    ): List<JiraComment> =
        try {
            // Newest-first page size for the ticket's discussion (`sources.jira`); the prompt caps the rendered section again.
            val max = sources.jira().comments.phaseContext
            val all = jiraClient.getComments(issueKey, max)
            val human = all.filterNot { DeliveryBotComment.isBot(it) }
            val skipped = all.size - human.size
            val skippedNote = if (skipped > 0) " ($skipped portal bot comment(s) skipped)" else ""
            notes +=
                when {
                    human.isEmpty() -> "Comments: NONE from people on the ticket$skippedNote — the discussion adds nothing."
                    // Only the newest page is fetched, so a full page means older comments exist unseen.
                    all.size >= max ->
                        "Comments: ${human.size} read$skippedNote — only the $max most recent were fetched, older ones exist."
                    else -> "Comments: ${human.size} read$skippedNote, complete."
                }
            human
        } catch (e: Exception) {
            logger.warn { "Failed to fetch Jira comments for $issueKey: ${e.message}" }
            notes += "Comments: could not be read (${e.message}) — the ticket may hold discussion you were never given."
            emptyList()
        }

    companion object {
        /** Scratch root for a task issue's own attachments, alongside the bug-fix flow's own root. */
        const val ATTACHMENT_ROOT = ".jira-scratch"

        /** Generous enough for any real ticket; a guard against a description that would blow the arg limit. */
        const val MAX_DESCRIPTION_CHARS = 20_000

        /** How many of a GitHub issue's newest comments from people a phase is given. */
        private const val MAX_GITHUB_COMMENTS = 50

        /** What a task made in Cruise lacks, said as the notes say what Jira could not give. */
        const val IN_CRUISE_NOTE =
            "Tracker: NONE — this task was made in Cruise and has no Jira issue: no comments, attachments, fields or " +
                "linked designs exist; its title and text are everything there is."

        /** As many links as a phase can fetch without turning into a crawl of everything the ticket mentions. */
        const val MAX_DESCRIPTION_LINKS = 20
    }
}
