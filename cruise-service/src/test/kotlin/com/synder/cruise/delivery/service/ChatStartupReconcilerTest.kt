package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.domain.ChatMessage
import com.synder.cruise.delivery.domain.ChatMessageRole
import com.synder.cruise.delivery.domain.ChatTurnStatus
import com.synder.cruise.delivery.repository.ChatMessageRepository
import com.synder.cruise.delivery.repository.ChatRepository
import java.time.Instant
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

// Kotlin rejects the null a bare Mockito matcher returns for a non-null parameter: the matcher is registered by the call,
// and the placeholder after ?: is what Kotlin passes.
private fun anyUuid(): UUID = ArgumentMatchers.any(UUID::class.java) ?: UUID(0, 0)

private fun anyInstant(): Instant = ArgumentMatchers.any(Instant::class.java) ?: Instant.EPOCH

private fun anyMessage(): ChatMessage = ArgumentMatchers.any(ChatMessage::class.java) ?: ChatMessage(UUID(0, 0), ChatMessageRole.SYSTEM, content = "")

/**
 * The chat turns a restart cut off: every turn RUNNING since before this run began fails, and its chat is told why, each
 * chat in a transaction of its own. A turn this run claimed is never asked for; the database side of that, and of the
 * projects, is ChatStartupReconcilerIntegrationTest's.
 */
class ChatStartupReconcilerTest {
    private val chats = mock(ChatRepository::class.java)
    private val messages = mock(ChatMessageRepository::class.java)
    private val transactions = RecordedTransactions()
    private val bootedAt = Instant.parse("2026-12-01T09:00:00Z")
    private val reconciler = ChatStartupReconciler(chats, messages, transactions).also { it.bootedAt = bootedAt }

    /** What the chats were told. */
    private val saved = mutableListOf<ChatMessage>()

    /** The chats whose turn was failed, in order. */
    private val failed = mutableListOf<UUID>()

    private val first = UUID.randomUUID()
    private val second = UUID.randomUUID()

    init {
        doAnswer { (it.getArgument(0) as ChatMessage).also(saved::add) }.`when`(messages).save(anyMessage())
    }

    /** [cutOff] are the chats RUNNING since before the boot; those in [ended] are no longer RUNNING by the time each is failed. */
    private fun running(
        vararg cutOff: UUID,
        ended: Set<UUID> = emptySet(),
    ) {
        `when`(chats.findIdsByTurnStatusAndUpdatedAtBefore(ChatTurnStatus.RUNNING, bootedAt)).thenReturn(cutOff.toList())
        doAnswer {
            val id = it.getArgument<UUID>(0)
            if (id in ended) {
                0
            } else {
                failed += id
                1
            }
        }.`when`(chats).failTurn(anyUuid(), anyInstant())
    }

    @Test
    fun `a turn left RUNNING by the previous run fails, and its chat says the server restarted during the answer`() {
        running(first, second)

        reconciler.reconcileOnStartup()

        assertThat(failed).containsExactly(first, second)
        assertThat(saved.map { it.chatId }).containsExactly(first, second)
        assertThat(saved).allSatisfy {
            assertThat(it.role).isEqualTo(ChatMessageRole.SYSTEM)
            assertThat(it.content).isEqualTo("The server restarted during this answer: send the message again.")
        }
        // The status and the note of each chat go in one transaction: a chat is never FAILED with nothing to say why.
        assertThat(transactions.events).containsExactly("begin", "commit", "begin", "commit")
    }

    @Test
    fun `a turn that is no longer RUNNING when its turn comes keeps its status, and its chat is told nothing`() {
        running(first, second, ended = setOf(first))

        reconciler.reconcileOnStartup()

        assertThat(failed).containsExactly(second)
        assertThat(saved.map { it.chatId }).containsExactly(second)
    }

    @Test
    fun `a chat that cannot be written is left as it is, and the next one goes on`() {
        running(first, second)
        doAnswer {
            val id = it.getArgument<UUID>(0)
            if (id == first) throw IllegalStateException("the connection was lost")
            failed += id
            1
        }.`when`(chats).failTurn(anyUuid(), anyInstant())

        reconciler.reconcileOnStartup()

        assertThat(failed).containsExactly(second)
        assertThat(saved.map { it.chatId }).containsExactly(second)
        assertThat(transactions.events).containsExactly("begin", "rollback", "begin", "commit")
    }

    @Test
    fun `with no turn cut off, nothing is written`() {
        running()

        reconciler.reconcileOnStartup()

        assertThat(failed).isEmpty()
        assertThat(saved).isEmpty()
        assertThat(transactions.events).isEmpty()
    }
}
