package com.synder.cruise.delivery.dto

import java.util.UUID

/** A live project of the organization, and the credentials its Claude runs may sign in with. */
data class ClaudeProjectSubscription(
    val id: UUID,
    val key: String,
    val name: String,
    /** The subscription's: `ORG`, `PROJECT` (a token of its own) or `NONE`. */
    val source: String,
    val last4: String?,
    val owner: String?,
    /** The open pause of the credential its runs use now — the subscription or the API key, as [method] says. */
    val pause: ClaudePauseInfo?,
    /** How its Claude runs sign in: `SUBSCRIPTION` or `API_KEY`. */
    val method: String = "SUBSCRIPTION",
    /** The API key's: `ORG`, `PROJECT` (a key of its own) or `NONE`. */
    val apiKeySource: String = "NONE",
    val apiKeyLast4: String? = null,
)
