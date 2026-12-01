package com.synder.cruise.tenancy

import com.synder.cruise.configuration.WebSocketEventPublisher
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.domain.Chat
import com.synder.cruise.delivery.domain.ChatMessage
import com.synder.cruise.delivery.engine.ClaudeCreditWatch
import com.synder.cruise.delivery.engine.ClaudeProcessEnvironment
import com.synder.cruise.delivery.repository.ChatMessageRepository
import com.synder.cruise.delivery.repository.ChatRepository
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.delivery.service.AgentSessionManager
import com.synder.cruise.delivery.service.ChatSessionRunner
import com.synder.cruise.delivery.service.PhaseStartPool
import com.synder.cruise.delivery.service.PhaseStarts
import com.synder.cruise.delivery.service.SessionWorkspaceManager
import com.synder.cruise.delivery.service.SlotReservation
import com.synder.cruise.shared.jpa.BaseEntity
import com.synder.cruise.sources.canonicalSourceSettings
import com.synder.cruise.sources.collector.SourceCollectorPool
import java.io.File
import java.time.Instant
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.mockito.ArgumentMatchers
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.mockito.stubbing.Answer
import org.springframework.context.annotation.AnnotationConfigApplicationContext
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.Import
import org.springframework.scheduling.annotation.Async
import org.springframework.scheduling.annotation.EnableAsync
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager

class TenantHandOverTest {
    private val acme = Tenant(UUID.randomUUID(), UUID.randomUUID(), "acme")

    @TempDir lateinit var tmp: File

    @Test
    fun `a phase start is prepared as the project that handed it over`() {
        val settings = mock(DeliverySettingsResolver::class.java)
        `when`(settings.getInt(DeliverySettingKeys.MAX_CONCURRENT_SESSIONS, 2)).thenReturn(2)
        val pool = PhaseStartPool(settings)
        val seen = CompletableFuture<Tenant?>()

        TenantContext.run(acme) { pool.submit { seen.complete(TenantContext.get()) } }

        assertThat(seen.get(5, TimeUnit.SECONDS)).isEqualTo(acme)
        pool.shutDown()
    }

    @Test
    fun `work handed to Spring's executor runs as the project that handed it over`() {
        val seen = CompletableFuture<Tenant?>()
        val wrapped = TenantContext.run(acme) { TenantTaskDecoratorConfig().tenantTaskDecorator().decorate { seen.complete(TenantContext.get()) } }

        Executors.newSingleThreadExecutor().apply {
            execute(wrapped)
            shutdown()
        }

        assertThat(seen.get(5, TimeUnit.SECONDS)).isEqualTo(acme)
    }

    /** What `@EnableAsync` does with [TenantTaskDecoratorConfig]: an `@Async` method runs on a thread of its own, as its caller's project. */
    @Test
    fun `an Async method runs on a thread of its own as the project that called it`() {
        AnnotationConfigApplicationContext(AsyncPortal::class.java).use { context ->
            val caller = Thread.currentThread()

            val (tenant, thread) = TenantContext.run(acme) { context.getBean(AsyncWork::class.java).record() }.get(5, TimeUnit.SECONDS)

            assertThat(tenant).isEqualTo(acme)
            assertThat(thread).isNotSameAs(caller)
            assertThat(thread.name).startsWith("SimpleAsyncTaskExecutor-")
        }
    }

    /** A pool's thread runs one caller's work after another's: the project of one must not stay on it for the next. */
    @Test
    fun `wrapped work leaves the thread that ran it as it found it`() {
        val other = Tenant(UUID.randomUUID(), UUID.randomUUID(), "other")
        val pool = Executors.newSingleThreadExecutor()
        try {
            pool.submit(TenantContext.run(acme) { TenantContext.wrap {} }).get(5, TimeUnit.SECONDS)

            assertThat(pool.submit(Callable { TenantContext.get() }).get(5, TimeUnit.SECONDS)).isNull()
        } finally {
            pool.shutdown()
        }
        val failing = TenantContext.run(acme) { TenantContext.wrap { error("boom") } }
        val after =
            TenantContext.run(other) {
                runCatching { failing.run() }
                TenantContext.get()
            }
        assertThat(after).describedAs("a thread running as another project gets it back, even when the work fails").isEqualTo(other)
    }

    @Test
    fun `a source collection runs as the project that asked for it`() {
        val pool = SourceCollectorPool(canonicalSourceSettings())
        val seen = CompletableFuture<Tenant?>()

        TenantContext.run(acme) { pool.submit { seen.complete(TenantContext.get()) } }

        assertThat(seen.get(5, TimeUnit.SECONDS)).isEqualTo(acme)
        pool.shutDown()
    }

    /**
     * A refusal heard as the transaction completes is reported on a thread of its own, onto the task of the same
     * project — the one [PhaseStarts.handOff] was called under, not whatever project the completion happens to run
     * as: a commit's callback can land on a thread that carries another request's context, or none.
     */
    @Test
    fun `a start the pool refuses after the commit is reported as the project that handed it over`() {
        val sessions = mock(AgentSessionManager::class.java)
        `when`(sessions.reserveSlot(ArgumentMatchers.any(UUID::class.java) ?: UUID(0, 0))).thenAnswer { SlotReservation(it.arguments[0] as UUID) }
        val starts = PhaseStarts(sessions) { throw RejectedExecutionException("the portal is shutting down") }
        val reported = CompletableFuture<Tenant?>()
        val other = Tenant(UUID.randomUUID(), UUID.randomUUID(), "other")

        TransactionSynchronizationManager.initSynchronization()
        try {
            TenantContext.run(acme) {
                starts.handOff(starts.begin(UUID.randomUUID(), "ACME-1"), onRefused = { reported.complete(TenantContext.get()) }) {}
            }
            // The completion runs as a different project than the hand-over did: the report must still name acme,
            // the one handOff captured — not "other", which is all the completion thread carries now.
            TenantContext.run(other) {
                TransactionSynchronizationManager.getSynchronizations().forEach { it.afterCompletion(TransactionSynchronization.STATUS_COMMITTED) }
            }
        } finally {
            TransactionSynchronizationManager.clearSynchronization()
        }

        assertThat(reported.get(5, TimeUnit.SECONDS)).isEqualTo(acme)
    }

    /**
     * A start handed over as nobody is prepared as nobody, whatever the completion runs as — not as
     * "no tenant set", which tenancy's reports name as a path to give a tenant.
     */
    @Test
    fun `a start handed over by nobody is prepared as nobody, whatever the completion runs as`() {
        val sessions = mock(AgentSessionManager::class.java)
        `when`(sessions.reserveSlot(ArgumentMatchers.any(UUID::class.java) ?: UUID(0, 0))).thenAnswer { SlotReservation(it.arguments[0] as UUID) }
        val starts = PhaseStarts(sessions) { it.run() }
        val prepared = CompletableFuture<Pair<Tenant?, Boolean>>()

        TransactionSynchronizationManager.initSynchronization()
        try {
            TenantContext.runAsNobody {
                starts.handOff(starts.begin(UUID.randomUUID(), "ACME-2")) { prepared.complete(TenantContext.get() to TenantContext.isNobody()) }
            }
            TenantContext.run(null) {
                TransactionSynchronizationManager.getSynchronizations().forEach { it.afterCompletion(TransactionSynchronization.STATUS_COMMITTED) }
            }
        } finally {
            TransactionSynchronizationManager.clearSynchronization()
        }

        assertThat(prepared.get(5, TimeUnit.SECONDS)).isEqualTo(null to true)
    }

    /** The reply reader outlives the request that started the turn: the answer it saves, and the chat it settles, are the project's. */
    @Test
    fun `a chat reply is saved as the project whose chat it is`() {
        val (saved, settled) = chatTurn { TenantContext.run(acme, it) }

        assertThat(saved).isEqualTo(acme to false)
        assertThat(settled).isEqualTo(acme to false)
    }

    /** A turn started as nobody is read as nobody to its end. */
    @Test
    fun `a chat reply started as nobody is saved as nobody`() {
        val (saved, settled) = chatTurn { TenantContext.runAsNobody(it) }

        assertThat(saved).isEqualTo(null to true)
        assertThat(settled).isEqualTo(null to true)
    }

    /**
     * A Chat turn of a fake CLI started as [startAs] runs it: what the reader ran as — tenant, and whether nobody — when
     * it saved the reply, and when it settled the chat.
     */
    private fun chatTurn(startAs: (() -> Boolean) -> Boolean): Pair<Pair<Tenant?, Boolean>, Pair<Tenant?, Boolean>> {
        File(tmp, "repo/.git").mkdirs()
        val cli =
            File(tmp, "fake-claude").apply {
                writeText("#!/bin/sh\necho '{\"type\":\"assistant\",\"message\":{\"content\":[{\"type\":\"text\",\"text\":\"an answer\"}]}}'\n")
                setExecutable(true)
            }
        val settings = mock(DeliverySettingsResolver::class.java)
        `when`(settings.getString(DeliverySettingKeys.REPOS_BASE_PATH, "/opt/repos")).thenReturn(tmp.absolutePath)
        `when`(settings.getString(DeliverySettingKeys.CLAUDE_BINARY, "claude")).thenReturn(cli.absolutePath)
        `when`(settings.getInt(DeliverySettingKeys.CHAT_MAX_TURNS, 30)).thenReturn(30)
        `when`(settings.getInt(DeliverySettingKeys.CHAT_TURN_TIMEOUT_MINUTES, 8)).thenReturn(8)
        val chat = Chat(taskId = null, title = "an idea", repoTargets = "repo", primaryRepo = "repo")
        BaseEntity::class.java
            .getDeclaredField("id")
            .apply { isAccessible = true }
            .set(chat, UUID.randomUUID())
        val chats = mock(ChatRepository::class.java)
        val messages = mock(ChatMessageRepository::class.java)
        val saved = CompletableFuture<Pair<Tenant?, Boolean>>()
        val settled = CompletableFuture<Pair<Tenant?, Boolean>>()
        `when`(messages.save(ArgumentMatchers.any(ChatMessage::class.java))).thenAnswer {
            saved.complete(TenantContext.get() to TenantContext.isNobody())
            it.getArgument(0)
        }
        // The turn is settled by one statement, answered or failed, whichever way this one ends.
        val settle =
            Answer {
                settled.complete(TenantContext.get() to TenantContext.isNobody())
                1
            }
        `when`(chats.endTurn(ArgumentMatchers.eq(chat.id!!) ?: chat.id!!, ArgumentMatchers.any(Instant::class.java) ?: Instant.EPOCH))
            .thenAnswer(settle)
        `when`(chats.failTurn(ArgumentMatchers.eq(chat.id!!) ?: chat.id!!, ArgumentMatchers.any(Instant::class.java) ?: Instant.EPOCH))
            .thenAnswer(settle)
        val runner =
            ChatSessionRunner(
                chats,
                messages,
                mock(WebSocketEventPublisher::class.java),
                settings,
                mock(DeliveryTaskRepository::class.java),
                mock(SessionWorkspaceManager::class.java),
                mock(ClaudeProcessEnvironment::class.java),
                mock(ClaudeCreditWatch::class.java),
            )

        try {
            assertThat(startAs { runner.startTurn(chat, "hello", null) }).isTrue()
            return saved.get(10, TimeUnit.SECONDS) to settled.get(10, TimeUnit.SECONDS)
        } finally {
            runner.shutdown()
        }
    }

    /** The smallest context `@Async` works in: `@EnableAsync`, the portal's configurer, and one bean with an `@Async` method. */
    @Configuration
    @EnableAsync
    @Import(TenantTaskDecoratorConfig::class)
    class AsyncPortal {
        @Bean
        fun asyncWork() = AsyncWork()
    }

    open class AsyncWork {
        /** The tenant this ran as, and the thread it ran on. */
        @Async
        open fun record(): CompletableFuture<Pair<Tenant?, Thread>> = CompletableFuture.completedFuture(TenantContext.get() to Thread.currentThread())
    }
}
