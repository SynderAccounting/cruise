package com.synder.cruise.security.dto

/**
 * How many agent sessions an organization may hold at once, of its own: `{"limit": n}`, or `{"limit": null}` for the
 * server's limit alone. Read from the body as a map ([of]), the one shape that tells `"limit": null` from a body without it,
 * as `PromptTemplateRequest` reads its own: a body without `limit`, with a key misspelled or any other key besides, or a
 * limit that is no whole number, is a bad request rather than a limit removed. That the limit is 1 or more is the
 * administration's to check.
 */
data class SessionLimitRequest(
    val limit: Int?,
) {
    companion object {
        private const val LIMIT = "limit"

        const val PROBLEM = "The body is {\"limit\": n}, a whole number, or {\"limit\": null} for the server's limit alone"

        /** The request [json] is, or [IllegalArgumentException] — a 400 — when it is not one. */
        fun of(json: Map<String, Any?>): SessionLimitRequest {
            require(json.keys == setOf(LIMIT)) { PROBLEM }
            // JSON gives a whole number in an Int's range as an Int; text, a fraction or a larger number is none.
            val limit =
                when (val raw = json[LIMIT]) {
                    null -> null
                    is Int -> raw
                    else -> throw IllegalArgumentException(PROBLEM)
                }
            return SessionLimitRequest(limit)
        }
    }
}
