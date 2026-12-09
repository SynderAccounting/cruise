package com.synder.cruise.notifications.slack.service

import com.fasterxml.jackson.databind.JsonNode
import com.synder.cruise.integration.slack.SlackClient
import java.util.UUID
import mu.KotlinLogging
import org.springframework.scheduling.annotation.Async
import org.springframework.stereotype.Service

private val logger = KotlinLogging.logger {}

/**
 * Where an event Slack sent organization [onEvent]'s app goes, off the request Slack wants answered at once:
 * - a mention of Cruise ([SlackMessage.APP_MENTION]) and a direct message ask for a task's status ([SlackStatusRequestsService]);
 * - a message that mentions Cruise is left to its mention event, which Slack sends as well — so it is answered once — unless it
 *   is a reply in a thread other than a status word, which may answer a question there;
 * - a status word posted in a task's channel asks for its status, and is never an answer;
 * - anything else may answer a question of Cruise's ([SlackAnswersService]).
 */
@Service
class SlackEventRouterService(
    private val slackAnswersService: SlackAnswersService,
    private val slackStatusRequestsService: SlackStatusRequestsService,
    private val slack: SlackClient,
) {
    @Async
    fun onEvent(
        orgId: UUID,
        event: JsonNode,
    ) {
        try {
            val message = SlackMessage.of(event)
            when {
                message == null -> slackAnswersService.onEvent(orgId, event)
                message.type == SlackMessage.APP_MENTION -> slackStatusRequestsService.mention(orgId, message)
                message.direct -> slackStatusRequestsService.direct(orgId, message)
                // A reply may answer the question of its thread — unless it is a status word, which its mention event answers.
                message.mentions(slack.botUserId()) -> {
                    if (message.inThread && !slackStatusRequestsService.isWord(orgId, message)) slackAnswersService.onEvent(orgId, event)
                }
                !slackStatusRequestsService.word(orgId, message) -> slackAnswersService.onEvent(orgId, event)
            }
        } catch (e: Exception) {
            logger.warn(e) { "Slack: an event of organization $orgId could not be handled: ${e.message}" }
        }
    }
}
