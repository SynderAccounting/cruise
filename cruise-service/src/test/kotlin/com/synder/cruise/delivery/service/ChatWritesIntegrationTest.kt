package com.synder.cruise.delivery.service

import com.synder.cruise.audit.AuditNote
import com.synder.cruise.configuration.PortalLinks
import com.synder.cruise.configuration.ProjectAddress
import com.synder.cruise.configuration.WebSocketEventPublisher
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.domain.Chat
import com.synder.cruise.delivery.domain.ChatMessage
import com.synder.cruise.delivery.domain.ChatMessageRole
import com.synder.cruise.delivery.domain.ChatTurnStatus
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.dto.ChatApproveRequest
import com.synder.cruise.delivery.engine.ClaudeCreditWatch
import com.synder.cruise.delivery.engine.ClaudeProcessEnvironment
import com.synder.cruise.delivery.repository.ChatMessageRepository
import com.synder.cruise.delivery.repository.ChatRepository
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.integration.jira.JiraClient
import com.synder.cruise.tenancy.AsSeedProject
import java.io.File
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.sql.DataSource
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.io.TempDir
import org.mockito.ArgumentMatchers
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.test.context.ActiveProfiles
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate

@Suppress("UNCHECKED_CAST")
private fun <T> anyOf(clazz: Class<T>): T = ArgumentMatchers.any(clazz) as T

/**
 * What a chat's own writes leave of what others wrote meanwhile, against a real database. A chat is read when a request
 * comes in and written seconds later — once Jira has made an issue, as its turn starts a session, as the turn ends — and in
 * between its turn is claimed or ended, its edit mode switched. Each write lands on the columns it is about and on no other:
 * a whole copy saved would put back what it read over what came since — a turn that ended back to RUNNING, and the chat
 * refuses every message until a restart. Every check reads the row with plain SQL, and every "meanwhile" is another
 * connection committing while the write is under way.
 *
 * Quartz is off: the scheduled passes must not write alongside the writes under test.
 */
@ExtendWith(AsSeedProject::class)
@SpringBootTest(properties = ["spring.quartz.auto-startup=false"])
@ActiveProfiles("test")
@Tag("integration")
class ChatWritesIntegrationTest {
    @Autowired lateinit var chats: ChatRepository

    @Autowired lateinit var messages: ChatMessageRepository

    @Autowired lateinit var tasks: DeliveryTaskRepository

    @Autowired lateinit var transactions: PlatformTransactionManager

    @Autowired lateinit var dataSource: DataSource

    @TempDir lateinit var repos: File

    private val jdbc by lazy { JdbcTemplate(dataSource) }

    /** The chats a test made: their messages go with them. */
    private val made = mutableListOf<UUID>()

    /** Once it exists, the CLI answers and ends. */
    private lateinit var release: File

    /** The stand-in for the Claude CLI: notes its arguments, waits for [release], answers. */
    private lateinit var cli: File

    /** Completed when a turn's end is announced. */
    private val ended = CompletableFuture<Boolean>()

    /** The runners a test made, and whether one of them started a turn: its end is waited for before the next test. */
    private val runners = mutableListOf<ChatSessionRunner>()
    private var turnStarted = false

    private val publisher =
        mock(WebSocketEventPublisher::class.java).also { publisher ->
            doAnswer {
                if (it.getArgument<String>(1) == ChatSessionRunner.DONE_MARKER) ended.complete(true)
                null
            }.`when`(publisher).publishChatUpdate(ArgumentMatchers.anyString(), ArgumentMatchers.anyString())
        }

    @BeforeEach
    fun setUp() {
        File(repos, "backend/.git").mkdirs()
        release = File(repos, "release")
        cli = File(repos, "claude")
        cli.writeText(
            "#!/bin/sh\n" +
                "printf '%s\\n' \"\$@\" > '${repos.path}/cli-arguments'\n" +
                "while [ ! -e '${release.path}' ]; do sleep 1; done\n" +
                "echo '{\"type\":\"assistant\",\"message\":{\"content\":[{\"type\":\"text\",\"text\":\"an answer\"}]}}'\n",
        )
        cli.setExecutable(true)
    }

    /** No CLI outlives a test: each answers once [release] exists, and its turn has ended before the rows go. */
    @AfterEach
    fun cleanUp() {
        release.createNewFile()
        if (turnStarted) ended.get(WAIT_SECONDS, TimeUnit.SECONDS)
        runners.forEach(ChatSessionRunner::shutdown)
        made.forEach { jdbc.update("DELETE FROM chats WHERE id = ?", it) }
        jdbc.update("DELETE FROM delivery_tasks WHERE issue_key LIKE 'CHW-%'")
        SecurityContextHolder.clearContext()
        // approve() leaves an audit note for the aspect, which is not running here.
        AuditNote.take()
    }

    /** A standalone chat of [ME]'s, its turn [turn], its CLI session [session]. */
    private fun chat(
        turn: ChatTurnStatus = ChatTurnStatus.IDLE,
        session: UUID? = null,
    ): UUID =
        checkNotNull(
            chats
                .save(
                    Chat(
                        title = "an idea",
                        repoTargets = "backend",
                        primaryRepo = "backend",
                        cliSessionId = session,
                        turnStatus = turn,
                        createdBy = ME,
                    ),
                ).id,
        ).also(made::add)

    private fun <T : Any> column(
        column: String,
        id: UUID,
        type: Class<T>,
    ): T? = jdbc.queryForObject("SELECT $column FROM chats WHERE id = ?", type, id)

    /** Another writer: its own thread, so its own connection and its own transaction, committed before this returns. */
    private fun meanwhile(
        sql: String,
        vararg args: Any,
    ) {
        val other = Executors.newSingleThreadExecutor()
        try {
            other.submit { jdbc.update(sql, *args) }.get(WAIT_SECONDS, TimeUnit.SECONDS)
        } finally {
            other.shutdownNow()
        }
    }

    private fun signedIn() {
        SecurityContextHolder.getContext().authentication = UsernamePasswordAuthenticationToken(ME, null, emptyList())
    }

    /** The service over the real chats, messages and tasks; what its paths here do not reach is mocked. */
    private fun service(
        jira: JiraClient = mock(JiraClient::class.java),
        settings: DeliverySettingsResolver = mock(DeliverySettingsResolver::class.java),
        fields: JiraCreateFields = mock(JiraCreateFields::class.java),
        engines: ChatEngines? = null,
    ) = ChatService(
        chats,
        messages,
        tasks,
        mock(ChatSessionRunner::class.java),
        settings,
        mock(DeliveryService::class.java),
        jira,
        fields,
        mock(JiraPhaseContextReader::class.java),
        ChatVisibility(chats),
        PortalLinks("") { ProjectAddress("acme", "web") },
        mock(LocalSessionPolicy::class.java),
        chatEngines = engines,
    )

    /** The runner over the real chats and messages, its CLI [cli]; [whileStarting] runs as a turn's start reads its settings. */
    private fun runner(whileStarting: () -> Unit = {}): ChatSessionRunner {
        val settings = mock(DeliverySettingsResolver::class.java)
        `when`(settings.getString(DeliverySettingKeys.REPOS_BASE_PATH, "/opt/repos")).thenAnswer {
            whileStarting()
            repos.absolutePath
        }
        `when`(settings.getString(DeliverySettingKeys.CLAUDE_BINARY, "claude")).thenReturn(cli.absolutePath)
        `when`(settings.getInt(DeliverySettingKeys.CHAT_TURN_TIMEOUT_MINUTES, 8)).thenReturn(8)
        `when`(settings.getInt(DeliverySettingKeys.CHAT_MAX_TURNS, 30)).thenReturn(30)
        `when`(settings.getInt(DeliverySettingKeys.CHAT_TURNS_PER_ORGANIZATION, 2)).thenReturn(2)
        return ChatSessionRunner(
            chats,
            messages,
            publisher,
            settings,
            mock(DeliveryTaskRepository::class.java),
            mock(SessionWorkspaceManager::class.java),
            mock(ClaudeProcessEnvironment::class.java),
            mock(ClaudeCreditWatch::class.java),
        ).also(runners::add)
    }

    /** Starts a turn of [chat], as read when its message came in, on [runner]. */
    private fun startTurn(
        runner: ChatSessionRunner,
        chat: Chat,
    ): Boolean = runner.startTurn(chat, "hello", null).also { if (it) turnStarted = true }

    /** The session the CLI was started with, as it noted its arguments. */
    private fun sessionOfTheCli(): String =
        File(repos, "cli-arguments")
            .readLines()
            .zipWithNext()
            .first { it.first == "--session-id" }
            .second

    /**
     * Until another connection to the database waits on a lock, as Postgres reports it: the write the test let go. False after
     * [WAIT_SECONDS] with none.
     */
    private fun awaitAWriterWaitingOnALock(): Boolean {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS)
        while (System.nanoTime() < deadline) {
            val waiting =
                jdbc.queryForObject(
                    "SELECT count(*) FROM pg_stat_activity " +
                        "WHERE datname = current_database() AND pid <> pg_backend_pid() AND wait_event_type = 'Lock'",
                    Int::class.java,
                )
            if ((waiting ?: 0) > 0) return true
            Thread.sleep(POLL_MILLIS)
        }
        return false
    }

    /**
     * Approve → Create task read the chat with its turn running, then spends seconds in Jira: the turn ends meanwhile, and
     * edit mode is switched on. The chat the approval read was saved whole once the task existed, turn RUNNING and all.
     */
    @Test
    fun `a task made from a chat takes it, and leaves its turn and edit mode as they were left meanwhile`() {
        val id = chat(turn = ChatTurnStatus.RUNNING)
        messages.save(ChatMessage(chatId = id, role = ChatMessageRole.ASSISTANT, content = "The brief."))
        val task = checkNotNull(tasks.save(DeliveryTask(issueKey = "CHW-1", summary = "Idea")).id)
        val jira = mock(JiraClient::class.java)
        `when`(
            jira.createIssue(
                ArgumentMatchers.anyString(),
                ArgumentMatchers.anyString(),
                ArgumentMatchers.anyString(),
                ArgumentMatchers.anyString(),
                ArgumentMatchers.anyMap(),
            ),
        ).thenAnswer {
            meanwhile("UPDATE chats SET turn_status = 'IDLE', edit_mode = true WHERE id = ?", id)
            "CHW-1"
        }
        val settings = mock(DeliverySettingsResolver::class.java)
        `when`(settings.jiraProjectKey()).thenReturn("CHW")
        val fields = mock(JiraCreateFields::class.java)
        `when`(fields.resolve(ArgumentMatchers.anyMap(), ArgumentMatchers.anyList())).thenReturn(emptyMap())
        signedIn()

        val answer = service(jira, settings, fields).approve(id, ChatApproveRequest("CREATE_TASK", title = "Idea"))

        assertThat(answer.message).isEqualTo("Created CHW-1 from this chat — it now lives on the task.")
        assertThat(column("task_id", id, UUID::class.java)).isEqualTo(task)
        assertThat(column("title", id, String::class.java)).isEqualTo("CHW-1: an idea")
        assertThat(column("turn_status", id, String::class.java)).describedAs("the turn as its end left it").isEqualTo("IDLE")
        assertThat(column("edit_mode", id, Boolean::class.java)).describedAs("edit mode as its switch left it").isTrue()
    }

    /** A message claims the turn after the switch read the chat: the switch saved the copy it read, turn IDLE and all. */
    @Test
    fun `edit mode switched while a message claims the turn leaves the turn claimed`() {
        val id = chat(session = UUID.randomUUID())
        var claimed = false
        val engines = mock(ChatEngines::class.java)
        `when`(engines.editRefusal(anyOf(Chat::class.java))).thenAnswer {
            if (!claimed) {
                claimed = true
                meanwhile("UPDATE chats SET turn_status = 'RUNNING' WHERE id = ?", id)
            }
            null
        }
        signedIn()

        val answer = TransactionTemplate(transactions).execute { service(engines = engines).setEditMode(id, true) }

        assertThat(claimed).isTrue()
        assertThat(column("turn_status", id, String::class.java)).describedAs("the turn the message claimed").isEqualTo("RUNNING")
        assertThat(column("edit_mode", id, Boolean::class.java)).isTrue()
        assertThat(column("cli_session_id", id, UUID::class.java)).describedAs("the session the switch reset").isNull()
        assertThat(answer?.editMode).isTrue()
    }

    /** Create task adopts the chat while its turn starts: the start saved the copy it read, task and title as they were. */
    @Test
    fun `a turn's new session is kept as the chat's, and nothing else of the chat is written`() {
        val id = chat(turn = ChatTurnStatus.RUNNING)
        val read = chats.findById(id).get()
        val task = checkNotNull(tasks.save(DeliveryTask(issueKey = "CHW-2", summary = "Idea")).id)
        release.createNewFile()
        val runner = runner { meanwhile("UPDATE chats SET task_id = ?, title = 'CHW-2: an idea' WHERE id = ?", task, id) }

        assertThat(startTurn(runner, read)).isTrue()
        assertThat(ended.get(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue()

        assertThat(column("cli_session_id", id, String::class.java)).isEqualTo(sessionOfTheCli())
        assertThat(column("task_id", id, UUID::class.java)).describedAs("the task that adopted the chat").isEqualTo(task)
        assertThat(column("title", id, String::class.java)).isEqualTo("CHW-2: an idea")
        assertThat(column("turn_status", id, String::class.java)).isEqualTo("IDLE")
    }

    /**
     * Edit mode is switched on, which resets the session, after the message read the chat and before its turn starts a
     * session: the turn's start saved the copy it read, read-only and with the new session, over the switch.
     */
    @Test
    fun `a switch of edit mode as a turn starts stands, and the turn's read-only session is not kept`() {
        val id = chat(turn = ChatTurnStatus.RUNNING)
        val read = chats.findById(id).get()
        release.createNewFile()
        val runner = runner { meanwhile("UPDATE chats SET edit_mode = true, cli_session_id = NULL WHERE id = ?", id) }

        assertThat(startTurn(runner, read)).isTrue()
        assertThat(ended.get(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue()

        assertThat(column("edit_mode", id, Boolean::class.java)).describedAs("edit mode as its switch left it").isTrue()
        assertThat(column("cli_session_id", id, UUID::class.java)).describedAs("the session the switch reset").isNull()
    }

    /**
     * Edit mode is switched on while the turn's end is being written: the end read the chat, then saved its copy once the
     * switch let go of the row, edit mode off again. The switch holds the row from before the CLI answers until the end is
     * seen waiting for it.
     */
    @Test
    fun `a turn's end leaves edit mode as a switch made while the end was written left it`() {
        val id = chat(turn = ChatTurnStatus.RUNNING)
        assertThat(startTurn(runner(), chats.findById(id).get())).isTrue()

        val endWaited =
            dataSource.connection.use { switching ->
                switching.autoCommit = false
                try {
                    switching.prepareStatement("UPDATE chats SET edit_mode = true WHERE id = ?").use {
                        it.setObject(1, id)
                        it.executeUpdate()
                    }
                    release.createNewFile()
                    awaitAWriterWaitingOnALock()
                } finally {
                    switching.commit()
                }
            }
        assertThat(ended.get(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue()

        assertThat(endWaited).describedAs("the turn's end waited for the switch's row").isTrue()
        assertThat(column("edit_mode", id, Boolean::class.java)).describedAs("edit mode as its switch left it").isTrue()
        assertThat(column("turn_status", id, String::class.java)).isEqualTo("IDLE")
    }

    private companion object {
        const val ME = "kate@acme.example"
        const val WAIT_SECONDS = 15L
        const val POLL_MILLIS = 20L
    }
}
