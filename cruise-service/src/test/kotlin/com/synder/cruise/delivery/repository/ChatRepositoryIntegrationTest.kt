package com.synder.cruise.delivery.repository

import com.synder.cruise.delivery.domain.Chat
import com.synder.cruise.tenancy.AsSeedProject
import com.synder.cruise.tenancy.TenantContext
import com.synder.cruise.tenancy.TestTenancy
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.sql.DataSource
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.ActiveProfiles
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate

/**
 * A chat's turn claimed and failed in one statement each, against a real database. Two messages sent at once both find the
 * chat free when they read it; what keeps them from both starting a turn is the claim, whose update waits for the other's
 * row and then finds the turn RUNNING. The second claim below is seen waiting for the first's row lock before the first
 * commits, so the outcome does not hang on timing.
 *
 * Quartz is off: the scheduled passes must not write alongside the statements under test.
 */
@ExtendWith(AsSeedProject::class)
@SpringBootTest(properties = ["spring.quartz.auto-startup=false"])
@ActiveProfiles("test")
@Tag("integration")
class ChatRepositoryIntegrationTest {
    @Autowired lateinit var chats: ChatRepository

    @Autowired lateinit var transactions: PlatformTransactionManager

    @Autowired lateinit var dataSource: DataSource

    private val jdbc by lazy { JdbcTemplate(dataSource) }

    private val title = "Chat repository test"

    @AfterEach
    fun cleanUp() {
        jdbc.update("DELETE FROM chats WHERE title = ?", title)
    }

    private fun chat(): UUID = checkNotNull(chats.save(Chat(title = title, repoTargets = "core", primaryRepo = "core")).id)

    private fun turnOf(id: UUID): String? = jdbc.queryForObject("SELECT turn_status FROM chats WHERE id = ?", String::class.java, id)

    @Test
    fun `a turn is claimed once until it ends, and a turn that ended can be claimed again`() {
        val id = chat()

        assertThat(chats.claimTurn(id, Instant.now())).isEqualTo(1)
        assertThat(turnOf(id)).isEqualTo("RUNNING")
        assertThat(chats.claimTurn(id, Instant.now())).describedAs("a second claim while the turn runs").isEqualTo(0)

        assertThat(chats.failTurn(id, Instant.now())).isEqualTo(1)
        assertThat(turnOf(id)).isEqualTo("FAILED")
        assertThat(chats.failTurn(id, Instant.now())).describedAs("a turn no longer running is not failed again").isEqualTo(0)

        assertThat(chats.claimTurn(id, Instant.now())).describedAs("a claim after a failed turn").isEqualTo(1)
        assertThat(chats.claimTurn(UUID.randomUUID(), Instant.now())).describedAs("a chat that is gone").isEqualTo(0)
    }

    @Test
    fun `of two claims at once, the one that waits for the other's row finds the turn taken`() {
        val id = chat()
        val firstClaimed = CountDownLatch(1)
        val commitFirst = CountDownLatch(1)
        // A thread for each claim, each as the seed project: the first holds its transaction open until told to commit.
        val threads = Executors.newFixedThreadPool(2)
        try {
            val first =
                CompletableFuture.supplyAsync({
                    TenantContext.run(TestTenancy.SEED) {
                        TransactionTemplate(transactions).execute {
                            chats.claimTurn(id, Instant.now()).also {
                                firstClaimed.countDown()
                                commitFirst.await(WAIT_SECONDS, TimeUnit.SECONDS)
                            }
                        }
                    }
                }, threads)
            assertThat(firstClaimed.await(WAIT_SECONDS, TimeUnit.SECONDS)).describedAs("the first claim ran").isTrue()

            val second = CompletableFuture.supplyAsync({ TenantContext.run(TestTenancy.SEED) { chats.claimTurn(id, Instant.now()) } }, threads)
            awaitClaimWaitingForLock()
            assertThat(second).describedAs("the second claim waits while the first is uncommitted").isNotDone()
            commitFirst.countDown()

            assertThat(first.get(WAIT_SECONDS, TimeUnit.SECONDS)).isEqualTo(1)
            assertThat(second.get(WAIT_SECONDS, TimeUnit.SECONDS)).isEqualTo(0)
            assertThat(turnOf(id)).isEqualTo("RUNNING")
        } finally {
            commitFirst.countDown()
            threads.shutdown()
            threads.awaitTermination(WAIT_SECONDS, TimeUnit.SECONDS)
        }
    }

    /** Until a claim's update is seen waiting for a lock: the second one, behind the first's uncommitted row. */
    private fun awaitClaimWaitingForLock() {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS)
        while (System.nanoTime() < deadline) {
            val waiting =
                jdbc.queryForObject(
                    "SELECT count(*) FROM pg_stat_activity WHERE wait_event_type = 'Lock' AND query LIKE 'UPDATE chats SET turn_status%'",
                    Int::class.java,
                )
            if (waiting == 1) return
            Thread.sleep(POLL_MILLIS)
        }
        throw AssertionError("no claim was seen waiting for the first one's row within $WAIT_SECONDS s")
    }

    private companion object {
        const val WAIT_SECONDS = 10L
        const val POLL_MILLIS = 20L
    }
}
