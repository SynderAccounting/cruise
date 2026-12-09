package com.synder.cruise.integration.slack

import com.fasterxml.jackson.databind.ObjectMapper
import com.slack.api.Slack
import com.slack.api.methods.request.chat.ChatPostMessageRequest
import com.synder.cruise.integration.ConnectionCheckFailed
import com.synder.cruise.integration.ConnectionTrouble
import com.synder.cruise.integration.CredentialResolver
import com.synder.cruise.integration.IntegrationKeys
import com.synder.cruise.integration.SlackApiException
import java.util.concurrent.ConcurrentHashMap
import mu.KotlinLogging
import org.springframework.stereotype.Component

private val logger = KotlinLogging.logger {}

@Component
class SlackClient(
    private val credentialResolver: CredentialResolver,
) {
    private val slack = Slack.getInstance()

    /** The bot user of each token Slack was asked about ([botUserId]): it never changes for a token. */
    private val botUsers = ConcurrentHashMap<String, String>()

    private fun token(): String = credentialResolver.resolve(IntegrationKeys.SLACK_TOKEN)

    /** Posts [text] — with [blocks], Slack's layout in JSON, when given, [text] then being what a notification shows — and answers its time. */
    fun sendMessage(
        channel: String,
        text: String,
        threadTs: String? = null,
        blocks: String? = null,
    ): String {
        val builder =
            ChatPostMessageRequest
                .builder()
                .token(token())
                .channel(channel)
                .text(text)
                .unfurlLinks(false)
        if (threadTs != null) {
            builder.threadTs(threadTs)
        }
        if (blocks != null) {
            builder.blocksAsString(blocks)
        }
        val response = slack.methods(token()).chatPostMessage(builder.build())
        if (!response.isOk) throw SlackRefusal("chat.postMessage", response.error, response.needed)
        logger.info { "Sent Slack message to $channel" }
        return response.ts
    }

    /** Replaces message [ts] of [channel] with [text] and [blocks]. Slack's `message_not_found` says it is gone ([SlackRefusal]). */
    fun updateMessage(
        channel: String,
        ts: String,
        text: String,
        blocks: String,
    ) {
        val response =
            slack.methods(token()).chatUpdate {
                it
                    .channel(channel)
                    .ts(ts)
                    .text(text)
                    .blocksAsString(blocks)
            }
        if (!response.isOk) throw SlackRefusal("chat.update", response.error, response.needed)
    }

    /** Says [text] in [channel] to [user] alone: nobody else sees it, and it is gone when they reload. */
    fun sendEphemeral(
        channel: String,
        user: String,
        text: String,
    ) {
        val response = slack.methods(token()).chatPostEphemeral { it.channel(channel).user(user).text(text) }
        if (!response.isOk) throw SlackRefusal("chat.postEphemeral", response.error, response.needed)
    }

    /** Pins message [ts] of [channel] to it; one pinned already is no refusal. Needs `pins:write`. */
    fun pin(
        channel: String,
        ts: String,
    ) {
        val response = slack.methods(token()).pinsAdd { it.channel(channel).timestamp(ts) }
        if (!response.isOk && response.error != "already_pinned") throw SlackRefusal("pins.add", response.error, response.needed)
    }

    fun sendDm(
        recipient: String,
        text: String,
    ): String {
        // Recipient may be a user ID (U…/W…) or a channel/group/IM ID (C…/G…/D…).
        // For channels we can post directly; for users we must open a DM first.
        if (recipient.firstOrNull() in CHANNEL_ID_PREFIXES) {
            return sendMessage(recipient, text)
        }
        val openResponse = slack.methods(token()).conversationsOpen { it.users(listOf(recipient)) }
        if (!openResponse.isOk) {
            throw SlackApiException("Cannot open DM with $recipient: ${openResponse.error}")
        }
        return sendMessage(openResponse.channel.id, text)
    }

    /** Opens a modal view in response to a slash command's trigger_id. */
    fun openModal(
        triggerId: String,
        view: Map<String, Any?>,
    ) {
        val response =
            slack.methods(token()).viewsOpen {
                it.triggerId(triggerId).viewAsString(
                    ObjectMapper()
                        .writeValueAsString(view),
                )
            }
        if (!response.isOk) {
            throw SlackApiException("views.open failed: ${response.error}")
        }
    }

    /**
     * Opens a channel named [name] — a [private] one, or one everyone in the workspace sees — and answers its id and name.
     * Slack's word for a refusal is [SlackRefusal.error]: `name_taken` for a name in use, `missing_scope` when the app may not
     * make such channels (`groups:write` for a private one, `channels:manage` for a public one).
     */
    fun createChannel(
        name: String,
        private: Boolean,
    ): Pair<String, String> {
        val response = slack.methods(token()).conversationsCreate { it.name(name).isPrivate(private) }
        if (!response.isOk) throw SlackRefusal("conversations.create", response.error, response.needed)
        return response.channel.id to response.channel.name
    }

    /** Invites [userIds] into [channelId]; one already in it is no refusal. */
    fun invite(
        channelId: String,
        userIds: List<String>,
    ) {
        if (userIds.isEmpty()) return
        val response = slack.methods(token()).conversationsInvite { it.channel(channelId).users(userIds) }
        if (!response.isOk && response.error != "already_in_channel") throw SlackRefusal("conversations.invite", response.error, response.needed)
    }

    /** Archives [channelId]; one archived already is no refusal. */
    fun archive(channelId: String) {
        val response = slack.methods(token()).conversationsArchive { it.channel(channelId) }
        if (!response.isOk && response.error != "already_archived") throw SlackRefusal("conversations.archive", response.error, response.needed)
    }

    /** The name Slack shows for [userId] — the display name, else the real one; null when it cannot say. */
    fun userName(userId: String): String? =
        try {
            val response = slack.methods(token()).usersInfo { it.user(userId) }
            if (response.isOk) {
                response.user
                    ?.profile
                    ?.displayName
                    ?.takeIf { it.isNotBlank() } ?: response.user?.realName?.takeIf { it.isNotBlank() }
            } else {
                null
            }
        } catch (_: Exception) {
            null
        }

    /** The address of message [ts] of [channel], as Slack links it; null when Slack cannot say. */
    fun permalink(
        channel: String,
        ts: String,
    ): String? =
        try {
            val response = slack.methods(token()).chatGetPermalink { it.channel(channel).messageTs(ts) }
            if (response.isOk) response.permalink else null
        } catch (_: Exception) {
            null
        }

    /**
     * The Slack user the app's bot is — what a mention of it is written with (`<@U…>`); null when there is no token or Slack
     * cannot say. Asked once per token.
     */
    fun botUserId(): String? {
        val token = credentialResolver.resolveOrNull(IntegrationKeys.SLACK_TOKEN)?.takeIf { it.isNotBlank() } ?: return null
        botUsers[token]?.let { return it }
        return try {
            val response = slack.methods(token).authTest { it }
            response.userId?.takeIf { response.isOk && it.isNotBlank() }?.also { botUsers[token] = it }
        } catch (_: Exception) {
            null
        }
    }

    /** Whether the open organization has a Slack bot token at all. */
    fun isConfigured(): Boolean = !credentialResolver.resolveOrNull(IntegrationKeys.SLACK_TOKEN).isNullOrBlank()

    /** The Slack user with [email], or null when Slack knows none or cannot say. Requires users:read.email. */
    fun userIdByEmail(email: String): String? =
        try {
            val response = slack.methods(token()).usersLookupByEmail { it.email(email) }
            if (response.isOk) response.user?.id else null
        } catch (_: Exception) {
            null
        }

    /** Returns the email of a Slack user, or null if unavailable. Requires users:read.email. */
    fun lookupEmail(userId: String): String? =
        try {
            val response = slack.methods(token()).usersInfo { it.user(userId) }
            if (response.isOk) response.user?.profile?.email else null
        } catch (_: Exception) {
            null
        }

    /**
     * Slack's connection check, as the open project uses it. Returns when Slack accepts the token; throws
     * [ConnectionCheckFailed] with why not — no token set, a token Slack refuses, with the word Slack refused it by, a
     * Slack that does not answer — in a sentence that says what to do.
     */
    fun check() {
        val token =
            credentialResolver.resolveOrNull(IntegrationKeys.SLACK_TOKEN)
                ?: throw ConnectionCheckFailed(ConnectionTrouble.notSet(NAME, NAME, listOf("its bot token")))
        val response =
            try {
                slack.methods(token).authTest { it }
            } catch (e: Exception) {
                throw ConnectionCheckFailed(ConnectionTrouble.of(NAME, NAME, e), e)
            }
        if (!response.isOk) throw ConnectionCheckFailed(refused(response.error))
    }

    companion object {
        /** Slack, as a sentence names it — and the card of its values. */
        private const val NAME = "Slack"

        /** Slack answered and refused the token: [error] is the word it refused it by — `invalid_auth`, `token_revoked`. */
        internal fun refused(error: String?): String {
            val said = error?.takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty()
            return "$NAME refused the token$said. Save a working bot token in ${ConnectionTrouble.where(NAME)}."
        }

        private val CHANNEL_ID_PREFIXES = setOf('C', 'G', 'D')
    }
}
