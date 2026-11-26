package com.synder.cruise.integration.jira

import com.fasterxml.jackson.databind.ObjectMapper

/** Own mapper: this runs from catch blocks, so it must not depend on an injected bean being reachable. */
private val errorMapper = ObjectMapper()

private const val MAX_LENGTH = 300

/** The "<operation> failed (<status>): <sentence>" framing JiraClient.retry puts around an HTTP error. */
private val OPERATION_FAILED = Regex("""^\w+ failed \([^)]*\):\s*(.*)$""", RegexOption.DOT_MATCHES_ALL)

/**
 * The human sentence inside a Jira failure.
 *
 * Jira refuses a transition with `transitionIssue failed (400 BAD_REQUEST): {"errorMessages":[…],"errors":{…}}`,
 * and showing that verbatim buries the only part an operator can act on — usually a workflow validator's own
 * words, or the fields a transition screen requires. Falls back to the message with the integration plumbing
 * stripped, so an auth or network failure still reads as a sentence.
 */
fun jiraErrorText(raw: String?): String {
    if (raw.isNullOrBlank()) return "Jira gave no reason"
    fromJsonBody(raw)?.let { return it }
    return fallbackSentence(raw.trim()).take(MAX_LENGTH)
}

/** Jira's error body: `errorMessages` (validator/workflow text) and/or `errors` (field id → message). */
private fun fromJsonBody(raw: String): String? {
    val start = raw.indexOf('{')
    if (start < 0) return null
    val body = runCatching { errorMapper.readTree(raw.substring(start)) }.getOrNull() ?: return null
    val parts = mutableListOf<String>()
    body["errorMessages"]?.forEach { message ->
        message
            .asText()
            ?.trim()
            ?.takeIf(String::isNotEmpty)
            ?.let(parts::add)
    }
    // convertValue instead of iterating the node's own fields: the field-iteration API has moved between
    // Jackson versions, this one has not.
    body["errors"]?.let { errors ->
        runCatching { errorMapper.convertValue(errors, Map::class.java) }
            .getOrNull()
            ?.forEach { (field, message) -> parts.add("$field: $message") }
    }
    return parts.joinToString("; ").ifBlank { null }
}

/** No JSON, or JSON that said nothing: keep the sentence, drop the wire framing around it. */
private fun fallbackSentence(raw: String): String {
    var text = raw.removePrefix("[Jira]").trim() // added by IntegrationException
    // A JSON body we could get nothing out of is noise — but the status code in front of it is not, so the
    // framing stays in that case; it is all an operator has to go on.
    val jsonStart = text.indexOf('{')
    if (jsonStart >= 0) {
        text =
            text
                .take(jsonStart)
                .trim()
                .trimEnd(':')
                .trim()
    }
    val sentence =
        OPERATION_FAILED
            .find(text)
            ?.groupValues
            ?.get(1)
            ?.trim()
    return (if (sentence.isNullOrBlank()) text else sentence).ifBlank { "Jira gave no reason" }
}
