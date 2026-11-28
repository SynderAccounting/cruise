package com.synder.cruise.integration

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import org.springframework.web.client.RestClientResponseException

/**
 * Why a connection's check failed, in one sentence for whoever looks at the connection — what is wrong and what to do
 * ([ConnectionCheckFailed]). The Dashboard shows it to every member of the project, so it names no address and no secret:
 * a service that did not answer is said so without where Cruise asked, and what the service said is given only when it is
 * a short message of its own with no address in it.
 */
object ConnectionTrouble {
    /**
     * [service]'s check threw [error]. [card] is the card its values are set on (Organization settings → [card]);
     * [ownAddress]: the organization sets the service's address too, so an address saved wrong is a thing to check.
     */
    fun of(
        service: String,
        card: String,
        error: Throwable,
        ownAddress: Boolean = false,
    ): String {
        val said = answerOf(error)?.let { ": $it" }.orEmpty()
        val where = where(card)
        return when (val status = statusOf(error)) {
            null ->
                "$service did not answer: Cruise could not reach it, or it took too long. " +
                    (if (ownAddress) "Check its address in $where, and test " else "Test ") + "the connection again in a minute."
            UNAUTHORIZED ->
                "$service refused the credentials (401$said): they are wrong, were revoked or have expired. " +
                    "Save working ones in $where."
            FORBIDDEN ->
                "$service blocked the call (403$said): the credentials are known but may not do this — check what the account " +
                    "behind them is allowed in $service."
            NOT_FOUND ->
                "$service answered 404$said: " +
                    if (ownAddress) {
                        "the address saved in $where does not lead to its API."
                    } else {
                        "it does not know the account behind the credentials."
                    }
            else -> "$service answered $status$said."
        }
    }

    /** Nothing to check [service] with: [missing] names what is not set, in the page's words. */
    fun notSet(
        service: String,
        card: String,
        missing: List<String>,
    ): String {
        val one = missing.size == 1
        return "$service is not connected: ${missing.joinToString(", ")} ${if (one) "is" else "are"} not set. " +
            "Set ${if (one) "it" else "them"} in ${where(card)}."
    }

    /** Where a connection's values are set, as the end of a sentence. */
    fun where(card: String): String = "Organization settings → $card (or the project's settings, where it has its own)"

    /** The HTTP status of the answer behind [error], when the service answered at all. */
    fun statusOf(error: Throwable): Int? = responseOf(error)?.statusCode?.value()

    /**
     * What the service said when it refused the call behind [error], short and in its own words: a message field of its
     * JSON answer, or a plain line of text. Null when it never answered, said nothing readable — a page of HTML, say — or
     * named an address.
     */
    fun answerOf(error: Throwable): String? {
        val body = responseOf(error)?.responseBodyAsString?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val tree = runCatching { mapper.readTree(body) }.getOrNull()
        val said = if (tree != null && tree.isContainerNode) messageIn(tree) else body.takeUnless { it.startsWith("<") }
        return said
            ?.lineSequence()
            ?.firstOrNull { it.isNotBlank() }
            ?.trim()
            ?.trimEnd('.')
            ?.takeIf { it.isNotEmpty() && it.length <= MAX_SAID && !ADDRESS.containsMatchIn(it) }
    }

    private fun responseOf(error: Throwable): RestClientResponseException? =
        generateSequence(error) { it.cause }.take(MAX_CAUSE_DEPTH).filterIsInstance<RestClientResponseException>().firstOrNull()

    /** The first message a JSON answer carries, under any of the names services give it. */
    private fun messageIn(tree: JsonNode): String? =
        MESSAGE_FIELDS.firstNotNullOfOrNull { field ->
            val node = tree.path(field)
            when {
                node.isTextual -> node.asText()
                node.isArray -> node.firstOrNull { it.isTextual }?.asText()
                node.isObject -> node.path("message").takeIf { it.isTextual }?.asText()
                else -> null
            }?.takeIf { it.isNotBlank() }
        }

    private val mapper = ObjectMapper()

    /** The names a refusal's words go by in the answers of the services the portal connects to. */
    private val MESSAGE_FIELDS = listOf("message", "errorMessages", "err", "error")

    private val ADDRESS = Regex("https?://", RegexOption.IGNORE_CASE)

    private const val MAX_SAID = 160
    private const val MAX_CAUSE_DEPTH = 6
    private const val UNAUTHORIZED = 401
    private const val FORBIDDEN = 403
    private const val NOT_FOUND = 404
}
