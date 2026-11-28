package com.synder.cruise.integration.slack

import com.synder.cruise.integration.SlackApiException

/**
 * Slack answered and refused: [error] is its word for why (`name_taken`, `not_in_channel`, `missing_scope`), [needed] the
 * permission it asked for when one was missing.
 */
class SlackRefusal(
    method: String,
    val error: String?,
    val needed: String? = null,
) : SlackApiException(
        "$method refused: ${error ?: "no reason given"}" + (needed?.let { " — the Slack app needs the $it permission" }.orEmpty()),
    )
