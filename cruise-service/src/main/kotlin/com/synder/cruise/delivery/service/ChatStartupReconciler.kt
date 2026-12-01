package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.domain.ChatMessage
import com.synder.cruise.delivery.domain.ChatMessageRole
import com.synder.cruise.delivery.domain.ChatTurnStatus
import com.synder.cruise.delivery.repository.ChatMessageRepository
import com.synder.cruise.delivery.repository.ChatRepository
import java.time.Instant
import java.util.UUID
import mu.KotlinLogging
import org.springframework.stereotype.Component
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate

private val logger = KotlinLogging.logger {}

/**
 * Fails the chat turns a server restart cut off. A turn's CLI does not outlive the portal, and only the turn's own end
 * settles its chat ([ChatSessionRunner]): a chat left RUNNING would refuse every message after it. At startup, once per
 * project, every chat whose turn is RUNNING since before this run began is marked FAILED, and the chat says why in a system
 * message, where a turn that ends with no reply says so too.
 *
 * The portal answers requests while the startup passes run, so a turn claimed since the boot is this run's and left alone:
 * only a RUNNING chat last written before [bootedAt] was cut off. Each chat is failed and told in a transaction of its own;
 * one that cannot be is logged and stays as it is, and the next goes on.
 */
@Component
class ChatStartupReconciler(
    private val chatRepository: ChatRepository,
    private val messageRepository: ChatMessageRepository,
    transactionManager: PlatformTransactionManager,
) {
    /** When this run began, before any request: a turn claimed earlier was the previous run's. Visible for tests. */
    internal var bootedAt: Instant = Instant.now()

    private val transaction = TransactionTemplate(transactionManager)

    fun reconcileOnStartup() {
        val cutOff = chatRepository.findIdsByTurnStatusAndUpdatedAtBefore(ChatTurnStatus.RUNNING, bootedAt)
        if (cutOff.isEmpty()) {
            logger.info { "chat-startup: no chat turn was cut off by the restart" }
            return
        }
        val failed = cutOff.count { failCutOff(it) }
        logger.info { "chat-startup: $failed of ${cutOff.size} chat turn(s) cut off by the restart marked FAILED" }
    }

    /**
     * Fails chat [id]'s turn and tells the chat why, together; false when the turn is no longer RUNNING, or the chat could
     * not be written.
     */
    private fun failCutOff(id: UUID): Boolean =
        try {
            transaction.execute {
                val failed = chatRepository.failTurn(id, Instant.now()) == 1
                if (failed) messageRepository.save(ChatMessage(chatId = id, role = ChatMessageRole.SYSTEM, content = RESTARTED))
                failed
            } == true
        } catch (e: Exception) {
            logger.error(e) { "chat-startup: could not fail the turn of chat $id that the restart cut off — left as it is: ${e.message}" }
            false
        }

    companion object {
        /** What a chat whose turn the restart cut off says. */
        const val RESTARTED = "The server restarted during this answer: send the message again."
    }
}
