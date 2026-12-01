package com.synder.cruise.delivery.service

import com.synder.cruise.audit.AuditNote
import com.synder.cruise.configuration.PortalLinks
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.config.PrimaryRepo
import com.synder.cruise.delivery.config.RepoNames
import com.synder.cruise.delivery.domain.Chat
import com.synder.cruise.delivery.domain.ChatMessage
import com.synder.cruise.delivery.domain.ChatMessageRole
import com.synder.cruise.delivery.domain.ChatTurnStatus
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.dto.ChatApproveRequest
import com.synder.cruise.delivery.dto.ChatApproveResponse
import com.synder.cruise.delivery.dto.ChatMessageResponse
import com.synder.cruise.delivery.dto.ChatModelsResponse
import com.synder.cruise.delivery.dto.ChatResponse
import com.synder.cruise.delivery.dto.ChatSummary
import com.synder.cruise.delivery.dto.ChatSummaryResponse
import com.synder.cruise.delivery.dto.CreateCruiseTaskRequest
import com.synder.cruise.delivery.dto.TaskCreateFieldDto
import com.synder.cruise.delivery.dto.TaskCreateFormResponse
import com.synder.cruise.delivery.repository.ChatMessageRepository
import com.synder.cruise.delivery.repository.ChatRepository
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.integration.jira.JiraClient
import java.time.Instant
import java.util.UUID
import mu.KotlinLogging
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.security.access.AccessDeniedException
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

private val logger = KotlinLogging.logger {}

@Service
class ChatService(
    private val chatRepository: ChatRepository,
    private val messageRepository: ChatMessageRepository,
    private val taskRepository: DeliveryTaskRepository,
    private val runner: ChatSessionRunner,
    private val deliverySettingsResolver: DeliverySettingsResolver,
    private val deliveryService: DeliveryService,
    private val jiraClient: JiraClient,
    private val jiraCreateFields: JiraCreateFields,
    private val jiraPhaseContextReader: JiraPhaseContextReader,
    private val chatVisibility: ChatVisibility,
    private val portalLinks: PortalLinks,
    /** Whether the chat's project may run a Claude turn on this server ([LocalSessionPolicy]). */
    private val localSessions: LocalSessionPolicy,
    /** Where a new task goes. Null only in tests that build this by hand: a Jira issue. */
    private val newTaskTarget: NewTaskTarget? = null,
    /** What a new chat can be started on. Null only in tests that build this by hand: a chat keeps what its request named. */
    private val chatModels: ChatModels? = null,
    /** The engines a chat answers on. Null only in tests that build this by hand: every chat is Claude's. */
    private val chatEngines: ChatEngines? = null,
) {
    /**
     * Throws [LocalSessionRefused] when the open project cannot run a turn of [chat] now — its engine not connected, its
     * Claude credential missing or paused, the sandbox off for an engine it holds to reading ([ChatEngines.refusal]).
     */
    private fun checkCanAnswer(chat: Chat) {
        val engines = chatEngines ?: return localSessions.checkAgent(claude = true)
        engines.refusal(engines.of(chat))?.let { throw LocalSessionRefused(it) }
    }

    /** What a new chat is started on, from what its request named ([ChatModels.chosen]). */
    private fun startedOn(
        engine: String?,
        model: String?,
    ): ChatModel = chatModels?.chosen(engine, model) ?: ChatModel(engine, model)

    /**
     * The task's chat, made when it has none — on [engine] and [model], which a chat that exists already ignores: a chat
     * goes on as it was started.
     */
    @Transactional
    fun getOrCreateForTask(
        taskId: UUID,
        engine: String? = null,
        model: String? = null,
    ): ChatResponse {
        val existing = chatRepository.findByTaskId(taskId)
        if (existing != null) return existing.toResponse()
        val startedOn = startedOn(engine, model)

        val task =
            taskRepository.findById(taskId).orElseThrow {
                IllegalArgumentException("Delivery task $taskId not found")
            }
        val repos = task.repoTargets.map { it.repo }
        val primaryRepoSetting = PrimaryRepo.orderOf(deliverySettingsResolver)
        val primaryRepo =
            repos.firstOrNull { it == primaryRepoSetting } ?: repos.firstOrNull()
                ?: throw IllegalStateException("Task $taskId has no repositories for the chat to read")
        val chat =
            Chat(
                taskId = taskId,
                title = "${task.issueKey}${task.summary?.let { ": $it" } ?: ""}",
                repoTargets = repos.joinToString(","),
                primaryRepo = primaryRepo,
                createdBy = currentUser(),
                engine = startedOn.engine,
                model = startedOn.model,
            )
        return try {
            chatRepository.save(chat).toResponse()
        } catch (e: DataIntegrityViolationException) {
            logger.warn { "Concurrent chat creation for task $taskId — using the existing one" }
            (
                chatRepository.findByTaskId(taskId)
                    ?: throw IllegalStateException("Chat for task $taskId vanished after a unique-constraint conflict")
            ).toResponse()
        }
    }

    /** Read-only lookup of a task's chat; null if none exists yet (opening the tab must not create one). */
    @Transactional(readOnly = true)
    fun findForTask(taskId: UUID): ChatResponse? = chatRepository.findByTaskId(taskId)?.toResponse()

    @Transactional(readOnly = true)
    fun getChat(chatId: UUID): ChatResponse = findChat(chatId).toResponse()

    /**
     * MANAGER/LEAD/PROJECT_MANAGER toggle (gated at the controller). Resets the CLI session so the next turn starts fresh,
     * told the new mode. Written in one statement on the mode and the session alone ([ChatRepository.switchEditMode]): a save
     * of the chat read here would put its turn back as it was then, over a claim or an end that came since. The answer is the
     * chat read again, as that statement left it.
     */
    @Transactional
    fun setEditMode(
        chatId: UUID,
        editMode: Boolean,
    ): ChatResponse {
        val chat = findChat(chatId)
        // Writing is Claude's, by its Edit and Write tools: a chat on Codex or Gemini reads, and is told why it cannot edit.
        if (editMode) chatEngines?.editRefusal(chat)?.let { throw IllegalStateException(it) }
        chatRepository.switchEditMode(chatId, editMode, Instant.now())
        return findChat(chatId).toResponse()
    }

    fun postMessage(
        chatId: UUID,
        content: String,
    ): ChatMessageResponse {
        require(content.isNotBlank()) { "Message cannot be empty" }
        val chat = findChat(chatId)
        // The quick answer while a turn runs, before the gates below are asked; the claim further down is what decides.
        if (chat.turnStatus == ChatTurnStatus.RUNNING) throw IllegalStateException(TURN_RUNNING)
        // Before the turn is claimed and the message stored: a refused turn leaves the chat as it was — the
        // organization's own turns at their cap among the refusals.
        checkCanAnswer(chat)
        runner.checkTurnCap()

        val task = chat.taskId?.let { taskRepository.findById(it).orElse(null) }
        if (chat.editMode && task?.phaseStatus == PhaseStatus.RUNNING) {
            throw IllegalStateException("This task has a running phase — pause edit mode until it finishes.")
        }
        // Captured before this turn's message is stored: it is the cutoff for "what happened on the ticket
        // since the agent last spoke", and a resumed session is told only that.
        val lastTurnAt = messageRepository.findByChatIdOrderByCreatedAtAsc(chatId).lastOrNull()?.createdAt

        // The turn is claimed in one statement: of two messages sent at once, both of which read the chat free above, one
        // gets the turn and the other is refused as a message sent while it runs, with nothing stored.
        if (chatRepository.claimTurn(chatId, Instant.now()) == 0) throw IllegalStateException(TURN_RUNNING)

        // From here the chat refuses every other message, and once the runner holds the turn only the turn's own end settles
        // it. Whatever keeps the turn from getting that far fails it here, with why, and reaches the caller as it is.
        val userMsg =
            try {
                val stored =
                    messageRepository.save(
                        ChatMessage(
                            chatId = chatId,
                            role = ChatMessageRole.USER,
                            phase = task?.phase?.name,
                            content = content,
                            author = currentUser(),
                        ),
                    )
                startTurn(chat, task, content, lastTurnAt)
                stored
            } catch (e: Exception) {
                failTurnNotStarted(chatId, e)
                throw e
            }
        return userMsg.toResponse()
    }

    /**
     * Hands [chat]'s turn, RUNNING already, to the runner with the context it is given; throws when the turn does not start.
     * The runner refuses it as any start is refused, with that sentence, when another of the organization's chats took the
     * last place since the cap was asked ([ChatTurnsBusy]), or the project's credential went, its method changed or the
     * sandbox went off since the gate let the message in ([LocalSessionRefused]).
     */
    private fun startTurn(
        chat: Chat,
        task: DeliveryTask?,
        content: String,
        lastTurnAt: Instant?,
    ) {
        // Read on every turn, not once when the chat was created: a comment posted halfway through the
        // conversation is exactly what the chat needs to hear about, and the agent cannot fetch it itself.
        // A standalone chat has no ticket, so it costs no request.
        // A task made in Cruise has no ticket: its own text stands in for it.
        val jira = task?.let { if (it.inJira) jiraPhaseContextReader.readForChat(it.issueKey) else jiraPhaseContextReader.ownContext(it) }
        val preamble =
            ChatPromptBuilder.buildContextPreamble(
                issueKey = task?.issueKey,
                summary = task?.summary,
                phase = task?.phase?.name,
                repos =
                    chat.repoTargets
                        .split(",")
                        .map { it.trim() }
                        .filter { it.isNotEmpty() },
                editMode = chat.editMode,
                primaryRepo = chat.primaryRepo,
                jira = jira,
            )
        // The preamble only reaches a FRESH session; a resumed one is handed the delta instead.
        val ticketUpdate = jira?.let { ChatPromptBuilder.buildTicketUpdate(it, since = lastTurnAt) }

        if (!runner.startTurn(chat, content, preamble, ticketUpdate)) throw IllegalStateException(AGENT_NOT_STARTED)
    }

    /**
     * Fails the turn of chat [chatId] that [cause] kept from starting, while it is still RUNNING, and says why in the chat as
     * a system message: [cause]'s own sentence when it is a refusal — an [IllegalStateException], which the request is
     * answered with as it is — and a plain one otherwise, as an error's detail stays in the log. A failure to write this is
     * logged and goes no further: the caller hears of [cause].
     */
    private fun failTurnNotStarted(
        chatId: UUID,
        cause: Exception,
    ) {
        logger.warn { "Chat turn of chat $chatId did not start — marking it FAILED: ${cause.message}" }
        try {
            if (chatRepository.failTurn(chatId, Instant.now()) == 1) {
                systemNote(chatId, (cause as? IllegalStateException)?.message ?: ANSWER_NOT_STARTED)
            }
        } catch (e: Exception) {
            logger.error(e) { "Could not mark the turn of chat $chatId FAILED after it did not start: ${e.message}" }
        }
    }

    /** Lazily creates the task's chat on the FIRST message — opening the tab no longer creates a record. */
    fun postMessageToTask(
        taskId: UUID,
        content: String,
        engine: String? = null,
        model: String? = null,
    ): ChatMessageResponse {
        require(content.isNotBlank()) { "Message cannot be empty" }
        val chat = getOrCreateForTask(taskId, engine, model)
        return postMessage(UUID.fromString(chat.id), content)
    }

    /** Standalone sessions of other users are omitted entirely — see [isVisible]. */
    @Transactional(readOnly = true)
    fun listChats(): List<ChatSummary> {
        val chats = chatRepository.findAllByOrderByUpdatedAtDesc().filter { isVisible(it) }
        // One query for every key, not one per row — the issue key is how the list links a chat to its task.
        val issueKeys = issueKeysByTaskId(chats.mapNotNull { it.taskId }.distinct())
        return chats.map { c ->
            ChatSummary(
                id = c.id!!.toString(),
                taskId = c.taskId?.toString(),
                issueKey = c.taskId?.let { issueKeys[it] },
                createdBy = c.createdBy,
                title = c.title,
                repoTargets =
                    c.repoTargets
                        .split(",")
                        .map { it.trim() }
                        .filter { it.isNotEmpty() },
                turnStatus = c.turnStatus.name,
                status = c.status.name,
                messageCount = messageRepository.countByChatId(c.id!!),
                updatedAt = c.updatedAt?.toString(),
            )
        }
    }

    /** Issue keys for [taskIds], one query for the lot. Tasks deleted since simply drop out of the map. */
    private fun issueKeysByTaskId(taskIds: List<UUID>): Map<UUID, String> =
        if (taskIds.isEmpty()) emptyMap() else taskRepository.findAllById(taskIds).associate { it.id!! to it.issueKey }

    @Transactional
    fun createStandalone(
        title: String,
        repos: List<String>,
        engine: String? = null,
        model: String? = null,
    ): ChatResponse {
        require(title.isNotBlank()) { "Title cannot be empty" }
        val clean = repos.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        require(clean.isNotEmpty()) { "Pick at least one repository" }
        // A chat reads its repositories' clones, and may edit the first one's: only the project's own, by name. Whatever
        // else a request names — another project's directory, a path — would become the agent's working directory.
        val unknown = clean.filterNot { it in RepoNames.configured(deliverySettingsResolver) }
        require(unknown.isEmpty()) { "Not a repository of this project: ${unknown.joinToString(", ")}" }
        val startedOn = startedOn(engine, model)
        val chat =
            Chat(
                taskId = null,
                title = title.trim(),
                repoTargets = clean.joinToString(","),
                primaryRepo = clean.first(),
                createdBy = currentUser(),
                engine = startedOn.engine,
                model = startedOn.model,
            )
        return chatRepository.save(chat).toResponse()
    }

    @Transactional
    fun deleteChat(chatId: UUID) {
        val chat = findChat(chatId)
        // A turn that runs is stopped first, and has ended by the time the rows go: no CLI is left running for a chat that is
        // gone, and nothing the turn writes as it ends comes after the delete.
        runner.stopTurn(chatId)
        messageRepository.deleteByChatId(chatId)
        chatRepository.delete(chat)
    }

    /**
     * Turns the conversation into an action. NOT @Transactional on purpose: START_PHASE delegates to
     * DeliveryService (which spawns an async phase session and manages its own saves), mirroring the
     * postMessage decision — a wrapping transaction would race the async writes.
     */
    fun approve(
        chatId: UUID,
        req: ChatApproveRequest,
    ): ChatApproveResponse {
        val chat = findChat(chatId)
        val brief =
            messageRepository
                .findByChatIdOrderByCreatedAtAsc(chatId)
                .lastOrNull { it.role == ChatMessageRole.ASSISTANT }
                ?.content
                ?: throw IllegalStateException("No agent reply yet — ask the agent to summarize the idea before approving.")

        // The response message reads well on its own, but the audit row should say WHICH action ran and on
        // what — the chat id alone means nothing to whoever reads the log later.
        AuditNote.set("chat ${chat.taskId?.let { "of a task" } ?: "standalone"} \"${chat.title.take(60)}\": ${req.action.uppercase()}")
        return when (req.action.uppercase()) {
            "SAVE_DOC" -> {
                systemNote(chatId, "📄 Brief exported")
                // No link. This used to hand one back for the UI to `window.open()` from an async callback —
                // which pop-up blockers stop, and which showed the markdown in a tab when they did not. The
                // download is now the menu item itself (an `<a download>` the operator clicks); all this
                // records is that it happened.
                ChatApproveResponse("Brief exported.")
            }
            "START_PHASE" -> {
                val taskId = chat.taskId ?: throw IllegalStateException("Start-phase is only available for a task-linked chat.")
                // A start is answered at once and prepared afterwards: what is true now is that it was accepted.
                deliveryService.startPhaseWithContext(taskId, brief)
                systemNote(chatId, "🚀 The start of the current phase was accepted, with the brief")
                ChatApproveResponse("The phase start was accepted with the chat's brief.")
            }
            "CREATE_TASK" -> {
                // A chat belongs to at most one task (`task_id` is unique), so a second task made from this
                // conversation could never have it: the task would be created bare while the chat stayed with
                // the first one. That is a duplicate ticket and nothing else, so refuse it here rather than
                // create it and quietly not link it. The menu item is gone from a task chat; this is the
                // backstop for a stale page or a direct API call.
                if (chat.taskId != null) {
                    throw IllegalStateException(
                        "This chat already belongs to a task, and a chat can only belong to one — a second task " +
                            "created from it would have no conversation of its own. Use \"Start phase with brief\" on the " +
                            "task, or start a new chat for the new idea.",
                    )
                }
                val description = req.description?.takeIf { it.isNotBlank() } ?: brief
                val summary =
                    (req.title?.takeIf { it.isNotBlank() } ?: description.lineSequence().firstOrNull()?.take(120) ?: "Idea from a chat").trim()
                val repos =
                    chat.repoTargets
                        .split(",")
                        .map { it.trim() }
                        .filter { it.isNotEmpty() }
                val key: String
                val newTaskId: UUID?
                if (newTaskTarget?.inJira() == false) {
                    // Made in Cruise: the summary is the task's own text, in the chat's repositories.
                    val made =
                        deliveryService.createInCruise(
                            CreateCruiseTaskRequest(title = summary, description = description, repos = repos),
                            currentUser(),
                        )
                    key = made.issueKey
                    newTaskId = UUID.fromString(made.id)
                } else {
                    val projectKey = deliverySettingsResolver.jiraProjectKey()
                    val extraFields = jiraCreateFields.resolve(req.fields ?: emptyMap(), repos)
                    key = jiraClient.createIssue(projectKey, summary, description, "Task", extraFields)
                    // createFromJira is @Transactional and we are not, so the row is committed once it returns —
                    // read it back for the id instead of trusting the response DTO.
                    newTaskId =
                        runCatching { deliveryService.createFromJira(key, currentUser()) }
                            .onFailure { logger.warn { "Created Jira $key but delivery task creation failed: ${it.message}" } }
                            .let { if (it.isSuccess) taskRepository.findByIssueKey(key)?.id else null }
                    if (req.attachSummary) {
                        runCatching { jiraClient.addAttachment(key, "chat-summary.md", description.toByteArray()) }
                            .onFailure { logger.warn { "Attaching summary to $key failed: ${it.message}" } }
                    }
                }
                val linked = newTaskId != null && adoptChatIntoTask(chatId, chat, key, newTaskId)
                systemNote(chatId, if (linked) "➕ Created task $key — this chat is now its Chat tab" else "➕ Created task $key")
                // The task is this project's, so its page is under this project's address.
                val portalProject = portalLinks.projectAddress()
                ChatApproveResponse(
                    message =
                        if (linked) {
                            "Created $key from this chat — it now lives on the task."
                        } else {
                            "Created $key from this chat."
                        },
                    link =
                        when {
                            linked -> portalLinks.taskPath(portalProject, key, tab = "chat")
                            newTaskId != null -> portalLinks.taskPath(portalProject, key)
                            // No portal task — its page would never resolve, so fall back to the list.
                            else -> portalLinks.listPath(portalProject)
                        },
                )
            }
            else -> throw IllegalArgumentException("Unknown approve action: ${req.action}")
        }
    }

    @Transactional(readOnly = true)
    fun taskCreateForm(): TaskCreateFormResponse {
        // Made in Cruise: no Jira project, no Jira fields to fill.
        if (newTaskTarget?.inJira() == false) return TaskCreateFormResponse(projectKey = null, fields = emptyList(), target = NewTaskTarget.CRUISE)
        val projectKey = deliverySettingsResolver.jiraProjectKey()
        val fields =
            jiraCreateFields.descriptors().map {
                TaskCreateFieldDto(
                    fieldId = it.fieldId,
                    label = it.label,
                    type = it.type.name.lowercase(),
                    required = it.required,
                    options = it.options,
                    repos = it.type == JiraFieldType.REPOS,
                    default = it.default,
                )
            }
        return TaskCreateFormResponse(projectKey, fields, target = NewTaskTarget.JIRA_AND_CRUISE)
    }

    // NOT @Transactional: the reads finish before the blocking CLI call, so a wrapping read-only tx would
    // only pin a DB connection for the whole (up to minutes-long) summary run — risking connection-pool starvation.
    fun generateSummary(chatId: UUID): ChatSummaryResponse {
        val chat = findChat(chatId)
        val transcript = messageRepository.findByChatIdOrderByCreatedAtAsc(chatId)
        require(transcript.any { it.role == ChatMessageRole.ASSISTANT }) { "Nothing to summarize yet." }
        checkCanAnswer(chat)
        val s = runner.generateSummary(chat, transcript)
        return ChatSummaryResponse(s.title, s.description)
    }

    /**
     * The brief as a file: the markdown, plus the name it should be saved under.
     *
     * Named after the chat — whose title carries the issue key for a task chat — because a downloads folder
     * full of `brief.md` says nothing about which idea each one was.
     */
    @Transactional(readOnly = true)
    fun briefDownload(chatId: UUID): BriefDownload {
        val chat = findChat(chatId) // visibility gate — the brief is the whole conversation's conclusion
        val brief =
            messageRepository
                .findByChatIdOrderByCreatedAtAsc(chatId)
                .lastOrNull { it.role == ChatMessageRole.ASSISTANT }
                ?.content
                ?: "No brief yet."
        return BriefDownload(fileName = briefFileName(chat.title), markdown = "# Chat brief\n\n$brief\n")
    }

    private fun briefFileName(title: String): String {
        val slug =
            title
                .lowercase()
                .replace(Regex("[^a-z0-9]+"), "-")
                .trim('-')
                .take(BRIEF_SLUG_MAX)
                .trim('-')
        // A title with nothing a file name can keep (all punctuation, or not Latin at all) still needs one.
        return if (slug.isEmpty()) "chat-brief.md" else "$slug-brief.md"
    }

    /**
     * Makes standalone chat [chatId] — [chat], as [approve] read it — the new task's chat, so the task's Chat tab shows the
     * conversation the task came from instead of offering a fresh empty one.
     *
     * Only the FIRST task created from a chat gets it: `task_id` is unique (one chat per task) and
     * re-pointing it would strip the earlier task of its Chat tab. [approve] now refuses CREATE_TASK on
     * a linked chat outright, and the link is written only while the chat still belongs to no task. `repoTargets`/`primaryRepo` are
     * left alone — they are the repos the idea was actually discussed over, and moving primaryRepo
     * would break `--resume` for the running CLI session.
     *
     * The task and the title are written alone, in one statement ([ChatRepository.adoptIntoTask]): [chat] was read before
     * Jira made the issue, seconds ago, and saved whole it would put its turn back as it was then — RUNNING over a turn that
     * ended meanwhile, and the chat would refuse every message after.
     *
     * Never fatal: the Jira issue and the task already exist by the time we get here, so a failure here
     * only costs the link.
     */
    private fun adoptChatIntoTask(
        chatId: UUID,
        chat: Chat,
        issueKey: String,
        taskId: UUID,
    ): Boolean {
        if (chat.taskId != null) {
            logger.info { "Chat $chatId already belongs to task ${chat.taskId} — leaving $issueKey unlinked" }
            return false
        }
        val title = if (chat.title.startsWith(issueKey)) chat.title else "$issueKey: ${chat.title}"
        return runCatching {
            val linked = chatRepository.adoptIntoTask(chatId, taskId, title, Instant.now()) == 1
            if (linked) {
                logger.info { "Linked chat $chatId to $issueKey" }
            } else {
                logger.info { "Chat $chatId belongs to a task already, or is gone — leaving $issueKey unlinked" }
            }
            linked
        }.getOrElse {
            logger.warn { "Could not link chat $chatId to $issueKey: ${it.message}" }
            false
        }
    }

    private fun systemNote(
        chatId: UUID,
        text: String,
    ) {
        messageRepository.save(ChatMessage(chatId = chatId, role = ChatMessageRole.SYSTEM, content = text))
    }

    /**
     * Every by-id path goes through here, so the visibility rule is enforced once instead of per endpoint —
     * a direct URL is no way around it.
     */
    private fun findChat(chatId: UUID): Chat {
        val chat = chatRepository.findById(chatId).orElseThrow { IllegalArgumentException("Chat $chatId not found") }
        if (!isVisible(chat)) {
            throw AccessDeniedException("This chat belongs to another user")
        }
        return chat
    }

    /** Whether the caller may see [chat]: the rule the chat's WebSocket topic is held to as well. */
    private fun isVisible(chat: Chat): Boolean = chatVisibility.isVisible(chat, SecurityContextHolder.getContext().authentication)

    private fun currentUser(): String? = SecurityContextHolder.getContext().authentication?.name

    /** What a new chat can be started on: the connected engines that run chats, and the models offered for each. */
    fun models(): ChatModelsResponse = chatModels?.offered() ?: ChatModelsResponse(emptyList())

    private fun Chat.toResponse(): ChatResponse =
        ChatResponse(
            id = id!!.toString(),
            taskId = taskId?.toString(),
            issueKey = taskId?.let { tid -> taskRepository.findById(tid).orElse(null)?.issueKey },
            createdBy = createdBy,
            title = title,
            repoTargets = repoTargets.split(",").map { it.trim() }.filter { it.isNotEmpty() },
            turnStatus = turnStatus.name,
            status = status.name,
            editMode = editMode,
            messages = messageRepository.findByChatIdOrderByCreatedAtAsc(id!!).map { it.toResponse() },
            engineName = chatModels?.nameOf(engine),
            model = model,
            editModeRefusal = chatEngines?.editRefusal(this),
        )

    private fun ChatMessage.toResponse(): ChatMessageResponse =
        ChatMessageResponse(
            id = id!!.toString(),
            role = role.name,
            phase = phase,
            author = author,
            content = content,
            createdAt = createdAt?.toString(),
        )

    private companion object {
        /** Long enough to tell two briefs apart, short enough to stay a sane file name. */
        const val BRIEF_SLUG_MAX = 60

        /** The refusal of a message sent while the chat's turn runs. */
        const val TURN_RUNNING = "A response is already being generated for this chat"

        /** The refusal of a turn the runner did not start. */
        const val AGENT_NOT_STARTED =
            "Could not start the chat's agent — the primary repo may not be initialized, or a turn is already running."

        /** What a chat says when its turn did not start for an error, whose detail is the log's. */
        const val ANSWER_NOT_STARTED = "The answer could not be started: send the message again."
    }
}
