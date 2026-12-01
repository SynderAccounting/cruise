package com.synder.cruise.delivery.service

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.configuration.WebSocketEventPublisher
import com.synder.cruise.delivery.config.BaseBranch
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.config.RepoNames
import com.synder.cruise.delivery.domain.Chat
import com.synder.cruise.delivery.domain.ChatMessage
import com.synder.cruise.delivery.domain.ChatMessageRole
import com.synder.cruise.delivery.engine.AgentEngine
import com.synder.cruise.delivery.engine.ChatLine
import com.synder.cruise.delivery.engine.ChatTurn
import com.synder.cruise.delivery.engine.ClaudeCreditPauses
import com.synder.cruise.delivery.engine.ClaudeCreditWatch
import com.synder.cruise.delivery.engine.ClaudeProcessEnvironment
import com.synder.cruise.delivery.engine.RunWatch
import com.synder.cruise.delivery.process.AgentProcessLauncher
import com.synder.cruise.delivery.process.AgentRun
import com.synder.cruise.delivery.process.AgentRuns
import com.synder.cruise.delivery.process.ReadOnlyRun
import com.synder.cruise.delivery.repository.ChatMessageRepository
import com.synder.cruise.delivery.repository.ChatRepository
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.shared.files.AgentFiles
import com.synder.cruise.shared.process.ChildProcesses
import com.synder.cruise.shared.process.ProcessTree
import com.synder.cruise.tenancy.TenantContext
import jakarta.annotation.PreDestroy
import java.io.File
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import mu.KotlinLogging
import org.springframework.stereotype.Component

private val logger = KotlinLogging.logger {}

@Component
class ChatSessionRunner(
    private val chatRepository: ChatRepository,
    private val messageRepository: ChatMessageRepository,
    private val wsPublisher: WebSocketEventPublisher,
    private val deliverySettingsResolver: DeliverySettingsResolver,
    private val taskRepository: DeliveryTaskRepository,
    private val workspaceManager: SessionWorkspaceManager,
    /** The chat's project's Claude sign-in and config directory — where `--resume` finds the chat's CLI session. */
    private val claudeEnvironment: ClaudeProcessEnvironment,
    /** A turn's output, watched for its subscription's credit running out. */
    private val creditWatch: ClaudeCreditWatch,
    /** The project's home, caches and temporary directory a turn and a summary run with ([AgentRuns]). */
    private val runs: AgentRuns = AgentRuns.UNCONFINED,
    /** Which organizations have a session limit of their own, and so a cap of their turns ([OrganizationSessionLimits]). */
    private val organizationLimits: OrganizationSessionLimits = OrganizationSessionLimits.NONE,
    /** The engines a chat can answer on ([ChatEngines]); null only in tests that build this by hand: every chat is Claude's. */
    private val engines: ChatEngines? = null,
) {
    private val parser = Parser()
    private val active = ConcurrentHashMap<UUID, Process>()

    /** The thread that follows each running turn to its end ([follow]): what [stopTurn] waits for. */
    private val readers = ConcurrentHashMap<UUID, Thread>()

    /**
     * The chats whose turn was asked to stop ([stopTurn]), each with when: a turn that had no CLI yet to kill finds its chat
     * here before its CLI would start, and does not start ([launch]). Guarded by itself — the lock a turn's CLI is started
     * and registered under, so a stop and a start never pass each other.
     */
    private val stops = HashMap<UUID, Instant>()

    /**
     * The chats whose turn is starting or running, each with the organization it works for — what the cap of turns per
     * organization counts (`delivery.chat-turns-per-organization`). Taken before a turn's CLI starts, given back when
     * it ends or does not start. Guarded by itself.
     */
    private val turns = HashMap<UUID, UUID?>()

    private val timeouts =
        Executors.newSingleThreadScheduledExecutor { r ->
            Thread(r, "chat-timeout").apply { isDaemon = true }
        }

    /**
     * Throws [ChatTurnsBusy] when the organization the current thread works for ([TenantContext]) has as many turns
     * running as `delivery.chat-turns-per-organization` allows. Asked before a message is stored, so a refused one
     * leaves the chat as it was; [startTurn] counts again as it takes its place, for two messages sent at once.
     *
     * Only an organization with a session limit of its own is capped ([OrganizationSessionLimits]). One with none runs its
     * turns uncapped, and so does work of no organization's.
     */
    fun checkTurnCap() {
        val organization = cappedOrganization() ?: return
        val cap = turnCap()
        synchronized(turns) {
            if (turns.values.count { it == organization } >= cap) throw ChatTurnsBusy(cap)
        }
    }

    /**
     * Starts a read-only Claude turn for [chat]. On the first turn a session id is generated and saved;
     * later turns resume it. Runs on a daemon thread; on completion persists the ASSISTANT message and
     * flips [Chat.turnStatus] back to IDLE (or FAILED). Returns false if a turn is already
     * running or the primary repo is missing (caller resets turnStatus).
     *
     * The turn takes its organization's place first: throws [ChatTurnsBusy], with nothing started, when the
     * organization is capped ([checkTurnCap]) and has as many turns running as `delivery.chat-turns-per-organization`
     * allows. The place is given back when the turn ends, or here when it does not start.
     */
    fun startTurn(
        chat: Chat,
        userContent: String,
        contextPreamble: String?,
        ticketUpdate: String? = null,
    ): Boolean {
        val chatId = chat.id!!
        val organization = currentOrganization()
        val capped = cappedOrganization()
        val cap = if (capped != null) turnCap() else 0
        synchronized(turns) {
            if (turns.containsKey(chatId)) {
                logger.warn { "Chat turn already running for chat $chatId" }
                return false
            }
            if (capped != null && turns.values.count { it == capped } >= cap) throw ChatTurnsBusy(cap)
            turns[chatId] = organization
        }
        var started = false
        try {
            started = launchTurn(chat, userContent, contextPreamble, ticketUpdate)
            return started
        } finally {
            if (!started) releaseTurn(chatId)
        }
    }

    /** [startTurn]'s CLI, once the turn holds its organization's place: false when it does not start. */
    private fun launchTurn(
        chat: Chat,
        userContent: String,
        contextPreamble: String?,
        ticketUpdate: String?,
    ): Boolean {
        val chatId = chat.id!!
        if (active.containsKey(chatId)) {
            logger.warn { "Chat turn already running for chat $chatId" }
            return false
        }

        val reposBasePath = deliverySettingsResolver.getString(DeliverySettingKeys.REPOS_BASE_PATH, "/opt/repos")
        val cwd = resolveCwd(chat, reposBasePath)
        if (!File(cwd, ".git").exists()) {
            logger.error { "Chat repo not initialized at $cwd (chat ${chat.id})" }
            return false
        }
        // Codex's and Gemini's turn: their CLI anew for each message, held to reading by the sandbox ([launchSandboxedTurn]).
        engines?.of(chat)?.takeUnless(engines::isClaude)?.let { engine ->
            return launchSandboxedTurn(chat, engine, cwd, reposBasePath, userContent, contextPreamble)
        }

        // Resume only if a prior turn actually produced a reply; otherwise start a fresh session
        // (first turn, or a retry after a failed turn that never created a resumable session).
        val hasHistory =
            messageRepository.findByChatIdOrderByCreatedAtAsc(chatId).any { it.role == ChatMessageRole.ASSISTANT }
        val resumed = chat.cliSessionId?.takeIf { hasHistory }
        val resume = resumed != null
        val sessionId: UUID = resumed ?: UUID.randomUUID().also { keepSession(chatId, it, chat.editMode) }
        val message = ChatPromptBuilder.composeTurnMessage(resume, contextPreamble, ticketUpdate, userContent)
        val binary = deliverySettingsResolver.getString(DeliverySettingKeys.CLAUDE_BINARY, "claude")
        val maxTurns = deliverySettingsResolver.getInt(DeliverySettingKeys.CHAT_MAX_TURNS, 30)
        val timeoutMinutes = deliverySettingsResolver.getInt(DeliverySettingKeys.CHAT_TURN_TIMEOUT_MINUTES, 8)
        val repos =
            chat.repoTargets
                .split(",")
                .map { it.trim() }
                .filter { it.isNotEmpty() }

        // Read-only mode adds the sibling repos as read context. Edit mode stays confined to the
        // primary repo (its task-branch worktree, or its main clone for a standalone chat) so any
        // write can only land where it belongs.
        val command =
            turnCommand(
                binary = binary,
                model = chat.model,
                editMode = chat.editMode,
                maxTurns = maxTurns,
                readDirs = siblingDirs(chat, repos, reposBasePath).map { it.absolutePath },
                resume = resume,
                sessionId = sessionId,
                message = message,
            )

        val pb = ChildProcesses.builder(command).directory(cwd).redirectErrorStream(true)
        val turn =
            try {
                runs.open(pb.environment())
            } catch (e: Exception) {
                logger.error { "Failed to prepare the chat CLI for chat $chatId: ${e.message}" }
                return false
            }
        // The project's Claude sign-in: a credential removed, or the method switched, since the gate let the turn in is the
        // chat's to hear — refused as the gate refuses, with its sentence — not the server log's alone.
        try {
            claudeEnvironment.apply(pb.environment())
        } catch (e: IllegalStateException) {
            turn.close()
            logger.warn { "Chat turn of chat $chatId not started: ${e.message}" }
            throw LocalSessionRefused(e.message ?: "Claude could not sign in")
        }
        try {
            pb.command(turn.command(command, pb.environment(), cwd, siblingDirs(chat, repos, reposBasePath)))
        } catch (e: Exception) {
            turn.close()
            logger.error { "Failed to start chat CLI for chat $chatId: ${e.message}" }
            return false
        }
        // A turn that finds the subscription's credit gone pauses it as a session would (ClaudeCreditWatch), and its chat says so.
        val watch = creditWatch.watch(pb.environment(), null)
        return launch(chatId, pb, turn, "chat CLI") { process ->
            follow(chatId, process, turn, timeoutMinutes, watch = watch) { raw ->
                val parsed = parser.parseLine(raw)
                if (parsed.assistantText == null && parsed.toolIndicator == null) null else ChatLine(parsed.assistantText, parsed.toolIndicator)
            }
        }
    }

    /**
     * Starts [pb]'s CLI as chat [chatId]'s turn, registers it and has [follow] follow it to its end — unless the turn was
     * asked to stop ([stopTurn]) before it got this far: then no CLI starts, [run] is closed, and this throws, with
     * [TURN_STOPPED]. A stop and a start meet under one lock: either the stop comes first and is found here, or the start
     * does, and the stop finds its CLI and its reader to stop. False, with [run] closed, when the CLI does not start — [cli]
     * names it in the log — or the chat has a turn registered already.
     */
    private fun launch(
        chatId: UUID,
        pb: ProcessBuilder,
        run: AgentRun,
        cli: String,
        follow: (Process) -> Unit,
    ): Boolean =
        synchronized(stops) {
            if (stops.remove(chatId) != null) {
                run.close()
                logger.info { "The turn of chat $chatId was stopped before its CLI started — not started" }
                throw IllegalStateException(TURN_STOPPED)
            }
            val process =
                try {
                    AgentProcessLauncher.start(pb)
                } catch (e: Exception) {
                    run.close()
                    logger.error { "Failed to start the $cli for chat $chatId: ${e.message}" }
                    return false
                }
            process.outputStream.close()
            if (active.putIfAbsent(chatId, process) != null) {
                logger.warn { "Chat turn already registered for chat $chatId — killing duplicate" }
                ProcessTree.kill(process)
                run.close()
                return false
            }
            follow(process)
            true
        }

    /**
     * A turn of a chat on an engine with no read-only mode of its own and no session to resume — Codex, Gemini
     * ([com.synder.cruise.delivery.engine.AgentEngine.chatTurn]). Its CLI is started anew, with every permission it has,
     * and handed the whole conversation: the preamble, what was said so far, the new message. What holds it to reading is
     * the session sandbox, which shows it the project read-only ([ReadOnlyRun]) — the turn goes into it whether or not
     * the switch is on, and on a server where no sandbox can run it is refused, with that reason ([LocalSessionRefused]);
     * so is one whose engine the project no longer has connected.
     */
    private fun launchSandboxedTurn(
        chat: Chat,
        engine: AgentEngine,
        cwd: File,
        reposBasePath: String,
        userContent: String,
        contextPreamble: String?,
    ): Boolean {
        val chatId = chat.id!!
        val engines = checkNotNull(engines)
        engines.editRefusal(chat)?.takeIf { chat.editMode }?.let { throw LocalSessionRefused(it) }
        engines.refusal(engine)?.let { throw LocalSessionRefused(it) }
        val timeoutMinutes = deliverySettingsResolver.getInt(DeliverySettingKeys.CHAT_TURN_TIMEOUT_MINUTES, 8)
        val repos =
            chat.repoTargets
                .split(",")
                .map { it.trim() }
                .filter { it.isNotEmpty() }
        val siblings = siblingDirs(chat, repos, reposBasePath)
        val prompt = ChatPromptBuilder.composeWholeConversation(contextPreamble, conversationBefore(chatId, userContent), userContent)

        val pb = ChildProcesses.builder(listOf(engine.displayName)).directory(cwd).redirectErrorStream(true)
        val run =
            try {
                runs.openConfined(pb.environment())
            } catch (e: LocalSessionRefused) {
                throw e
            } catch (e: Exception) {
                logger.error { "Failed to prepare the ${engine.displayName} CLI for chat $chatId: ${e.message}" }
                return false
            }
        val turn: ChatTurn =
            try {
                engines.signIn(engine, pb.environment())
                val prepared =
                    checkNotNull(
                        engine.chatTurn(prompt, chat.model, siblings.map { it.absolutePath }, run.temp),
                    ) { "${engine.displayName} runs no chat" }
                pb.command(run.command(prepared.command, pb.environment(), cwd, siblings, readOnly = ReadOnlyRun(engine.homeState)))
                prepared
            } catch (e: LocalSessionRefused) {
                // The sandbox went off since the gate let the turn in: refused as the gate refuses, with its sentence.
                run.close()
                throw e
            } catch (e: Exception) {
                run.close()
                logger.error { "Failed to start the ${engine.displayName} CLI for chat $chatId: ${e.message}" }
                return false
            }
        val output = turn.output
        return launch(chatId, pb, run, "${engine.displayName} CLI") { process ->
            follow(chatId, process, run, timeoutMinutes, answer = turn.answer, engineName = engine.displayName, read = output::line)
        }
    }

    /** What was said in [chatId] before the message a turn answers: every user's and the agent's message, oldest first. */
    private fun conversationBefore(
        chatId: UUID,
        userContent: String,
    ): List<Pair<Boolean, String>> {
        val said =
            messageRepository
                .findByChatIdOrderByCreatedAtAsc(chatId)
                .filter { it.role == ChatMessageRole.USER || it.role == ChatMessageRole.ASSISTANT }
        // The message being answered is stored before its turn starts: it is the new one, not part of what came before.
        val earlier =
            if (said.lastOrNull()?.let { it.role == ChatMessageRole.USER && it.content == userContent } ==
                true
            ) {
                said.dropLast(1)
            } else {
                said
            }
        return earlier.map { (it.role == ChatMessageRole.USER) to it.content }
    }

    /**
     * Follows a turn's [process] to its end on a thread of its own: each line of its output goes through [read] — the
     * agent's text is kept and shown as it comes, a tool is shown — and when the CLI ends the reply is saved and the chat
     * settled, its organization's place given back, its run's directory deleted. The reply is the file the CLI left it in
     * ([answer]) when it left one, else the text as it came. A turn of [engineName] that ends with no reply says so in the
     * chat, with what its CLI reported; Claude's is watched for its credential's limit instead ([watch]).
     */
    private fun follow(
        chatId: UUID,
        process: Process,
        turn: AgentRun,
        timeoutMinutes: Int,
        watch: RunWatch? = null,
        answer: File? = null,
        engineName: String? = null,
        read: (String) -> ChatLine?,
    ) {
        val timeoutTask =
            timeouts.schedule({
                if (active[chatId] === process) {
                    logger.warn { "Chat turn timed out for chat $chatId — killing" }
                    ProcessTree.kill(process)
                }
            }, timeoutMinutes.toLong(), TimeUnit.MINUTES)

        // The reader saves the reply and settles the chat when the CLI ends, minutes on: it works for the chat's project — or
        // as nobody, as the turn was started.
        val tenant = TenantContext.snapshot()
        Thread {
            TenantContext.runAs(tenant) {
                val sb = StringBuilder()
                var exit = -1
                // Whether the turn found its Claude subscription's limit reached and recorded a pause of it.
                var limitReached = false
                // What the CLI reported going wrong, its last few words: told to the chat when the turn ends with no reply.
                val problems = ArrayDeque<String>()
                try {
                    process.inputStream.bufferedReader().lineSequence().forEach { raw ->
                        // The CLI's word that the limit was reached is no part of the agent's reply: the chat says so below.
                        if (watch?.line(raw) != null) {
                            limitReached = true
                            return@forEach
                        }
                        val line = read(raw) ?: return@forEach
                        line.text?.let {
                            sb.append(it)
                            wsPublisher.publishChatUpdate(chatId.toString(), it)
                        }
                        line.tool?.let {
                            wsPublisher.publishChatUpdate(chatId.toString(), "$it\n")
                        }
                        line.problem?.let { keep(problems, it) }
                    }
                    exit = process.waitFor()
                    watch?.ended(failed = exit != 0)
                } catch (e: Exception) {
                    logger.error { "Chat turn error for chat $chatId: ${e.message}" }
                } finally {
                    // The turn's directory goes whatever the saves below do: its own finally (a save that throws would skip it).
                    var released = false
                    try {
                        // The file the CLI left its last message in is the reply whole; without one, the text as it came.
                        val content = (answerIn(answer, turn)?.takeIf { it.isNotBlank() } ?: sb.toString()).trim()
                        val replied = content.isNotEmpty() && saveReply(chatId, content)
                        if (content.isEmpty() && engineName != null) {
                            // A turn with no reply says so, with what its CLI reported — a quota, a refused key — not a bare failure.
                            try {
                                messageRepository.save(
                                    ChatMessage(
                                        chatId = chatId,
                                        role = ChatMessageRole.SYSTEM,
                                        content = noReply(engineName, exit, problems),
                                    ),
                                )
                            } catch (e: Exception) {
                                logger.warn { "Could not tell chat $chatId why $engineName gave no reply: ${e.message}" }
                            }
                        }
                        // A turn that Claude's limit ended says so in the chat, instead of failing with nothing to show for it.
                        if (limitReached) {
                            try {
                                messageRepository.save(
                                    ChatMessage(
                                        chatId = chatId,
                                        role = ChatMessageRole.SYSTEM,
                                        content = ClaudeCreditPauses.limitReached(watch?.pausedKind),
                                    ),
                                )
                            } catch (e: Exception) {
                                logger.warn { "Could not tell chat $chatId that Claude's limit was reached: ${e.message}" }
                            }
                        }
                        finish(chatId, answered = exit == 0 && replied)
                        timeoutTask.cancel(false)
                        active.remove(chatId, process)
                        // Its organization's place before the end is announced: a message sent on the announcement finds it free.
                        releaseTurn(chatId)
                        released = true
                        wsPublisher.publishChatUpdate(chatId.toString(), DONE_MARKER)
                    } finally {
                        // The place is given back whatever the saves above did — once: by then it may be another turn's.
                        if (!released) releaseTurn(chatId)
                        turn.close()
                        readers.remove(chatId, Thread.currentThread())
                    }
                }
            }
        }.apply {
            name = "chat-turn-$chatId"
            isDaemon = true
            // Known before it starts, so a stop of the turn finds it whenever it runs.
            readers[chatId] = this
        }.start()
    }

    /**
     * Saves [content] as the agent's reply in chat [chatId]. False, and logged, when it cannot be — the chat was deleted
     * while the turn ran, and the reply has no row to go under — for the turn's end goes on: it still has its CLI's
     * registration and its organization's place to give back.
     */
    private fun saveReply(
        chatId: UUID,
        content: String,
    ): Boolean =
        try {
            // An assistant message is not phase-tagged.
            messageRepository.save(ChatMessage(chatId = chatId, role = ChatMessageRole.ASSISTANT, phase = null, content = content))
            true
        } catch (e: Exception) {
            logger.warn { "Could not save the reply of chat $chatId — deleted while its turn ran, or not written: ${e.message}" }
            false
        }

    /** What the CLI left in [answer], read as a regular file of the run's own temporary directory; null when there is none. */
    private fun answerIn(
        answer: File?,
        run: AgentRun,
    ): String? {
        val temp = run.temp ?: return null
        if (answer == null) return null
        return try {
            AgentFiles.readText(answer, temp)?.take(MAX_ANSWER)
        } catch (e: Exception) {
            logger.warn { "Could not read the chat's answer $answer: ${e.message}" }
            null
        }
    }

    /**
     * Synchronous one-shot: summarizes [transcript] into a Jira task title+description via a FRESH
     * `claude -p` (no --resume, so no effect on the chat's live session). Blocks until the CLI exits
     * or the turn timeout elapses. Not persisted to the chat.
     */
    fun generateSummary(
        chat: Chat,
        transcript: List<ChatMessage>,
    ): GeneratedSummary {
        val reposBasePath = deliverySettingsResolver.getString(DeliverySettingKeys.REPOS_BASE_PATH, "/opt/repos")
        val cwd = RepoNames.directory(reposBasePath, chat.primaryRepo)
        val binary = deliverySettingsResolver.getString(DeliverySettingKeys.CLAUDE_BINARY, "claude")
        val timeoutMinutes = deliverySettingsResolver.getInt(DeliverySettingKeys.CHAT_TURN_TIMEOUT_MINUTES, 8)
        val convo =
            transcript
                .filter { it.role == ChatMessageRole.USER || it.role == ChatMessageRole.ASSISTANT }
                .joinToString("\n\n") { "${it.role.name}: ${it.content}" }
                .take(60_000)
        val prompt = "$SUMMARY_PROMPT\n\n<conversation>\n$convo\n</conversation>"
        // A chat on Codex or Gemini is summarized by its own engine, as its turns are answered: read-only, in the sandbox.
        engines?.of(chat)?.takeUnless(engines::isClaude)?.let { engine ->
            return parseSummary(sandboxedSummary(chat, engine, cwd, prompt, timeoutMinutes))
        }
        val command = summaryCommand(binary, chat.model, prompt)
        val pb = ChildProcesses.builder(command).directory(cwd).redirectErrorStream(true)
        val run = runs.open(pb.environment())
        val text =
            try {
                claudeEnvironment.apply(pb.environment())
                pb.command(run.command(command, pb.environment(), cwd))
                summaryText(chat, AgentProcessLauncher.start(pb), timeoutMinutes)
            } finally {
                run.close()
            }
        if (text.isEmpty()) throw IllegalStateException("Summary generation produced no output")
        return parseSummary(text)
    }

    /**
     * The summary of a chat on [engine] — Codex, Gemini: one run of its CLI as a turn's is, read-only in the sandbox
     * ([launchSandboxedTurn]), over [prompt]. Its text is the file the CLI left its answer in, else what its output said.
     */
    private fun sandboxedSummary(
        chat: Chat,
        engine: AgentEngine,
        cwd: File,
        prompt: String,
        timeoutMinutes: Int,
    ): String {
        val engines = checkNotNull(engines)
        engines.refusal(engine)?.let { throw LocalSessionRefused(it) }
        val pb = ChildProcesses.builder(listOf(engine.displayName)).directory(cwd).redirectErrorStream(true)
        val run = runs.openConfined(pb.environment())
        val problems = ArrayDeque<String>()
        val text =
            try {
                engines.signIn(engine, pb.environment())
                val turn = checkNotNull(engine.chatTurn(prompt, chat.model, emptyList(), run.temp)) { "${engine.displayName} runs no chat" }
                pb.command(run.command(turn.command, pb.environment(), cwd, readOnly = ReadOnlyRun(engine.homeState)))
                val said =
                    summaryText(chat, AgentProcessLauncher.start(pb), timeoutMinutes) { raw ->
                        val line = turn.output.line(raw)
                        line?.problem?.let { keep(problems, it) }
                        line?.text
                    }
                (answerIn(turn.answer, run)?.takeIf { it.isNotBlank() } ?: said).trim()
            } finally {
                run.close()
            }
        if (text.isEmpty()) throw IllegalStateException(noReply(engine.displayName, 0, problems).removePrefix("⚠ "))
        return text
    }

    /**
     * What the summary's [process] wrote, once it has ended — killed with what it started past [timeoutMinutes]: the
     * agent's text of each line, as [textOf] reads it (Claude's events unless told otherwise).
     */
    private fun summaryText(
        chat: Chat,
        process: Process,
        timeoutMinutes: Int,
        textOf: (String) -> String? = { raw -> parser.parseLine(raw).assistantText },
    ): String {
        process.outputStream.close()
        val sb = StringBuilder()
        val reader =
            Thread {
                try {
                    process.inputStream.bufferedReader().forEachLine { raw ->
                        textOf(raw)?.let { sb.append(it) }
                    }
                } catch (e: Exception) {
                    logger.warn { "Summary reader error for chat ${chat.id}: ${e.message}" }
                }
            }.apply {
                isDaemon = true
                start()
            }
        val finished = process.waitFor(timeoutMinutes.toLong(), TimeUnit.MINUTES)
        if (!finished) {
            ProcessTree.kill(process)
            throw IllegalStateException("Summary generation timed out")
        }
        reader.join(5_000)
        return sb.toString().trim()
    }

    /** The repositories a read-only chat reads besides its primary one; none for an edit chat, which stays in its own. */
    private fun siblingDirs(
        chat: Chat,
        repos: List<String>,
        reposBasePath: String,
    ): List<File> = if (chat.editMode) emptyList() else repos.filter { it != chat.primaryRepo }.map { RepoNames.directory(reposBasePath, it) }

    /**
     * Where the turn runs. A chat on a delivery task → that task branch's worktree, the same one its phase
     * sessions use ([SessionWorkspaceManager.prepare] creates or reuses it). A standalone chat has no branch
     * to stand on, so it reads the primary repo's main clone.
     *
     * Read-only chats used to read the main clone too — which sits on the base branch, so the phase documents
     * in `docs/{issueKey}/` and the code the agent had already written were both invisible, while the
     * preamble cheerfully told it to go read them there.
     */
    internal fun resolveCwd(
        chat: Chat,
        reposBasePath: String,
    ): File {
        val mainClone = RepoNames.directory(reposBasePath, chat.primaryRepo)
        val taskId = chat.taskId ?: return mainClone
        val task = taskRepository.findById(taskId).orElse(null) ?: return mainClone
        val target =
            task.repoTargets.firstOrNull { it.repo == chat.primaryRepo }
                ?: task.repoTargets.firstOrNull()
                ?: return mainClone
        return try {
            // Read here: a project that named no base branch has no worktree to cut, which is this block's failure too.
            val baseBranch = BaseBranch.require(deliverySettingsResolver)
            File(reposBasePath, workspaceManager.prepare(target.repo, target.branch, WorkspaceSpec.Branch(target.branch, baseBranch)))
        } catch (e: Exception) {
            // An edit chat writes where it stands, so it must never quietly degrade to the shared main clone:
            // those edits would land on everyone's base branch. A read-only chat only reads, and answering
            // from the base branch beats refusing the turn — the failure is logged either way.
            if (chat.editMode) throw e
            logger.warn { "chat: no task worktree for chat ${chat.id} (${e.message}) — reading ${chat.primaryRepo}'s main clone" }
            mainClone
        }
    }

    /**
     * Keeps [sessionId], just started in [editMode], as chat [chatId]'s session for its next turns to resume. The session
     * alone is written ([ChatRepository.keepSession]): the chat this turn was given was read when its message came in, and
     * saved whole it would put back its task, its title and its edit mode as they were then, over a Create task or a switch
     * of edit mode that came since. A switch since also drops the session, and that stands: this one is not kept.
     */
    private fun keepSession(
        chatId: UUID,
        sessionId: UUID,
        editMode: Boolean,
    ) {
        if (chatRepository.keepSession(chatId, sessionId, editMode, Instant.now()) == 0) {
            logger.info { "Chat $chatId switched edit mode, or is gone, as its turn started — its new session is not kept" }
        }
    }

    /**
     * Ends chat [chatId]'s turn — IDLE when it was [answered], FAILED otherwise — while it is still RUNNING, in one statement
     * on the turn alone ([ChatRepository.endTurn], [ChatRepository.failTurn]): a save of the chat would write back the copy
     * it read over whatever changed on the chat while the turn ran, a switch of edit mode or a Create task that adopted it.
     * A chat deleted meanwhile has no row to end. A failure to write is logged and goes no further, for the turn's end goes
     * on; the chat stays RUNNING until the next start of the portal fails the turn.
     */
    private fun finish(
        chatId: UUID,
        answered: Boolean,
    ) {
        val now = Instant.now()
        try {
            if (answered) chatRepository.endTurn(chatId, now) else chatRepository.failTurn(chatId, now)
        } catch (e: Exception) {
            logger.error(e) { "Could not end the turn of chat $chatId: ${e.message}" }
        }
    }

    /**
     * The chats whose turn has a live process now: what a project's deletion counts as a session running in it. A copy made
     * by going through the keys: `toSet()` reads the size first and, at one, takes that key after — which a turn ending in
     * between has removed, and the call failed.
     */
    fun runningChats(): Set<UUID> = HashSet(active.keys)

    /**
     * Stops [chatId]'s turn, as its chat is deleted. A turn that runs has its CLI killed with what it started, and this waits
     * — at most [STOP_WAIT_SECONDS] — for the turn to end as a killed turn ends: what it said so far saved, the chat settled
     * FAILED, its organization's place given back. A turn still starting — its message's Jira read, its worktree — has no
     * CLI yet to kill: the stop is kept, and that turn does not start once it gets so far ([launch]). Once this returns
     * nothing of the turn goes on: no CLI left reading, or in edit mode writing, the repository, and nothing the turn writes
     * as it ends comes after the chat's rows are gone.
     */
    fun stopTurn(chatId: UUID) {
        val process =
            synchronized(stops) {
                val now = Instant.now()
                // A stop no start came for — the chat had no turn starting — is forgotten once any start would be long over.
                stops.values.removeIf { it.isBefore(now.minus(STOPS_KEPT)) }
                stops[chatId] = now
                active[chatId]
            } ?: return
        val reader = readers[chatId]
        logger.info { "Stopping the turn of chat $chatId" }
        ProcessTree.kill(process)
        reader?.join(TimeUnit.SECONDS.toMillis(STOP_WAIT_SECONDS))
        if (reader?.isAlive == true) logger.warn { "The turn of chat $chatId had not ended ${STOP_WAIT_SECONDS}s after it was stopped" }
    }

    /** Gives back [chatId]'s place among its organization's turns. */
    private fun releaseTurn(chatId: UUID) {
        synchronized(turns) { turns.remove(chatId) }
    }

    /** `delivery.chat-turns-per-organization`; a value below 1 reads as the default. */
    private fun turnCap(): Int =
        deliverySettingsResolver
            .getInt(DeliverySettingKeys.CHAT_TURNS_PER_ORGANIZATION, DEFAULT_TURNS_PER_ORGANIZATION)
            .takeIf { it >= 1 } ?: DEFAULT_TURNS_PER_ORGANIZATION

    /** The organization the current thread works for; none for the platform's own work, nobody's, or with no tenant set. */
    private fun currentOrganization(): UUID? = TenantContext.get()?.takeUnless { it.isPlatform }?.orgId

    /** [currentOrganization] when it has a session limit of its own, and so a cap of its turns; null otherwise. */
    private fun cappedOrganization(): UUID? = currentOrganization()?.takeIf { organizationLimits.of(it) != null }

    @PreDestroy
    fun shutdown() {
        timeouts.shutdown()
    }

    companion object {
        /** Sentinel pushed on the WS channel when a turn ends so the UI can finalize immediately. */
        const val DONE_MARKER = "[[CHAT_DONE]]"

        /** What a chat may use: reading and searching the code, and the web. No shell, in either mode. */
        const val READ_TOOLS = "Read Grep Glob LS WebSearch WebFetch"

        /** Edit mode's: the same, and writing files. */
        const val EDIT_TOOLS = "$READ_TOOLS Edit Write MultiEdit"

        /** How many of a CLI's reported problems a turn keeps for the chat: its last ones. */
        const val KEPT_PROBLEMS = 3

        /** How much of an answer file is a reply. */
        const val MAX_ANSWER = 400_000

        /** How long [stopTurn] waits for a killed turn to end. */
        const val STOP_WAIT_SECONDS = 10L

        /**
         * How long a stop is kept for a turn still starting to find ([stopTurn]): any start, its Jira read and its worktree
         * included, is long over by then.
         */
        private val STOPS_KEPT: Duration = Duration.ofHours(1)

        /** What a turn stopped before its CLI started answers its message with: its chat is being deleted. */
        const val TURN_STOPPED = "The answer was stopped before it started: the chat was deleted."

        /** Keeps [problem] among a turn's last [KEPT_PROBLEMS] — once: a CLI says the same thing as an error and as a failed turn. */
        internal fun keep(
            problems: ArrayDeque<String>,
            problem: String,
        ) {
            if (problems.lastOrNull() == problem) return
            problems.addLast(problem)
            if (problems.size > KEPT_PROBLEMS) problems.removeFirst()
        }

        /** What a chat is told when [engineName]'s turn ended with no reply: how it ended, and what its CLI reported. */
        internal fun noReply(
            engineName: String,
            exit: Int,
            problems: Collection<String>,
        ): String {
            val said = problems.joinToString("\n") { it.trim() }.trim()
            val ended = if (exit == 0) "$engineName gave no reply." else "$engineName gave no reply: its CLI ended with code $exit."
            return if (said.isEmpty()) "⚠ $ended" else "⚠ $ended It reported:\n$said"
        }

        /**
         * The CLI's command for one turn of a chat. [model] is the one the chat was started on — left out when it named
         * none, and the CLI takes its own. Read-only: NO --dangerously-skip-permissions, and a whitelist of read tools.
         * [editMode]: file writes only (no Bash/arbitrary commands), auto-applied so that it does not block. [readDirs] are
         * readable beside the working directory. A first turn starts the session [sessionId]; a later one resumes it.
         */
        internal fun turnCommand(
            binary: String,
            model: String?,
            editMode: Boolean,
            maxTurns: Int,
            readDirs: List<String>,
            resume: Boolean,
            sessionId: UUID,
            message: String,
        ): List<String> =
            buildList {
                add(binary)
                modelFlag(model)
                add("--verbose")
                add("--output-format")
                add("stream-json")
                add("--allowedTools")
                if (editMode) {
                    add(EDIT_TOOLS)
                    add("--dangerously-skip-permissions")
                } else {
                    add(READ_TOOLS)
                }
                add("--max-turns")
                add(maxTurns.toString())
                readDirs.forEach {
                    add("--add-dir")
                    add(it)
                }
                add(if (resume) "--resume" else "--session-id")
                add(sessionId.toString())
                add("-p")
                add(message)
            }

        /** The CLI's command for a chat's summary: one turn of a session of its own, on the chat's [model]. */
        internal fun summaryCommand(
            binary: String,
            model: String?,
            prompt: String,
        ): List<String> =
            buildList {
                add(binary)
                modelFlag(model)
                add("--output-format")
                add("stream-json")
                add("--verbose")
                add("--allowedTools")
                add("Read Grep Glob")
                add("--max-turns")
                add("1")
                add("--session-id")
                add(UUID.randomUUID().toString())
                add("-p")
                add(prompt)
            }

        private fun MutableList<String>.modelFlag(model: String?) {
            if (model.isNullOrBlank()) return
            add("--model")
            add(model)
        }

        /** `delivery.chat-turns-per-organization` while it is unset (the seeded value is the same). */
        const val DEFAULT_TURNS_PER_ORGANIZATION = 2

        private val summaryMapper = ObjectMapper()

        const val SUMMARY_PROMPT =
            "You are turning a chat conversation into a Jira task. " +
                "Respond with ONLY a JSON object: {\"title\": \"...\", \"description\": \"...\"}. " +
                "\"title\" is a concise Jira summary (max ~120 chars, no surrounding quotes). " +
                "\"description\" is clear plain-prose paragraphs (problem, proposed solution, scope), " +
                "with blank lines between paragraphs and NO Markdown headings or bullet syntax. " +
                "Output the JSON object and nothing else."

        /** Extracts {title, description} from the model reply; falls back to first-line title + whole text. */
        fun parseSummary(raw: String): GeneratedSummary {
            extractJsonObject(raw)?.let { json ->
                try {
                    val node = summaryMapper.readTree(json)
                    val title = node["title"]?.asText()?.trim()
                    val description = node["description"]?.asText()?.trim()
                    if (!title.isNullOrBlank() && !description.isNullOrBlank()) {
                        return GeneratedSummary(title.take(240), description)
                    }
                } catch (_: Exception) {
                    // fall through to the plain-text fallback
                }
            }
            val firstLine =
                raw
                    .lineSequence()
                    .map { it.trim().trimStart('#', ' ') }
                    .firstOrNull { it.isNotBlank() } ?: "Idea from a chat"
            return GeneratedSummary(firstLine.take(120), raw)
        }

        private fun extractJsonObject(raw: String): String? {
            val start = raw.indexOf('{')
            val end = raw.lastIndexOf('}')
            return if (start >= 0 && end > start) raw.substring(start, end + 1) else null
        }
    }

    // ---- Parser from Task 7 stays exactly as-is below ----
    class Parser {
        private val mapper = ObjectMapper()

        data class ParsedLine(
            val assistantText: String?,
            val toolIndicator: String?,
            val done: Boolean,
        )

        fun parseLine(rawLine: String): ParsedLine {
            if (rawLine.isBlank()) return ParsedLine(null, null, false)
            val node: JsonNode =
                try {
                    mapper.readTree(rawLine)
                } catch (_: Exception) {
                    return ParsedLine(null, null, false)
                }
            return when (node["type"]?.asText()) {
                "assistant" -> {
                    val content = node["message"]?.get("content") ?: return ParsedLine(null, null, false)
                    val text = StringBuilder()
                    val tools = StringBuilder()
                    content.forEach { item ->
                        when (item["type"]?.asText()) {
                            "text" -> item["text"]?.asText()?.let { if (it.isNotBlank()) text.append(it) }
                            "tool_use" -> {
                                val name = item["name"]?.asText() ?: "?"
                                val arg = summarizeToolInput(item["input"])
                                tools
                                    .append("🔧 ")
                                    .append(name)
                                    .append(if (arg.isNotEmpty()) "($arg)" else "")
                                    .append('\n')
                            }
                        }
                    }
                    ParsedLine(
                        assistantText = text.toString().ifBlank { null },
                        toolIndicator = tools.toString().trimEnd().ifBlank { null },
                        done = false,
                    )
                }
                "result" -> ParsedLine(null, null, true)
                else -> ParsedLine(null, null, false)
            }
        }

        private fun summarizeToolInput(input: JsonNode?): String {
            if (input == null) return ""
            for (k in listOf("pattern", "file_path", "path", "query", "command", "url")) {
                input[k]?.asText()?.let { if (it.isNotBlank()) return it.take(120) }
            }
            return ""
        }
    }
}
