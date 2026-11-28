package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import java.net.URI

/**
 * Maps a Jira "Test server" label to the deployed test server's address, by the organization's pattern
 * ([DeliverySettingKeys.QA_TEST_SERVER_URL]): `"<Name>-<N>"` fills `{name}` with the name in lower case and `{number}`
 * with N. By the pattern `http://qa-{number}.{name}.example.com/`, `"Stage-1"` is `"http://qa-1.stage.example.com/"`.
 * The first organization's pattern is a row of its own: the address the code held before it was a setting.
 *
 * Null — and the UI shows the raw label as plain text — for a label that does not match (blank, no trailing number,
 * spaces, extra segments), and for every label while the organization sets no pattern: a test server's address is
 * nobody's by default.
 */
object TestServerUrl {
    private val LABEL = Regex("^([A-Za-z0-9]+)-(\\d+)$")

    const val NAME = "{name}"
    const val NUMBER = "{number}"

    /** [label]'s test server by [pattern]; null when either is missing or the label does not match. */
    fun from(
        label: String?,
        pattern: String?,
    ): String? {
        val template = pattern?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val match = LABEL.matchEntire(label?.trim().orEmpty()) ?: return null
        val (name, number) = match.destructured
        return template.replace(NAME, name.lowercase()).replace(NUMBER, number)
    }

    /** [label]'s test server by the pattern of the work running now. */
    fun from(
        label: String?,
        settings: DeliverySettingsResolver,
    ): String? {
        if (label.isNullOrBlank()) return null
        // Typed nullable on purpose: a mocked resolver answers null for a read nobody stubbed.
        val pattern: String? = settings.getString(DeliverySettingKeys.QA_TEST_SERVER_URL, "")
        return from(label, pattern)
    }

    /** Why [pattern] is no test-server address pattern, or null when it is one. Empty is one: no test server. */
    fun problem(pattern: String): String? {
        val template = pattern.trim()
        if (template.isEmpty()) return null
        if (!template.startsWith("http://", ignoreCase = true) && !template.startsWith("https://", ignoreCase = true)) {
            return "starts with http:// or https://"
        }
        val unknown = PLACEHOLDER.findAll(template).map { it.value }.firstOrNull { it != NAME && it != NUMBER }
        if (unknown != null) return "takes $NAME and $NUMBER only, not $unknown"
        val sample = template.replace(NAME, "stage").replace(NUMBER, "12")
        val host = runCatching { URI(sample).host }.getOrNull()
        return if (host.isNullOrEmpty()) "is an address with a host, such as https://qa-{number}.{name}.example.com/" else null
    }

    private val PLACEHOLDER = Regex("\\{[^}]*}")
}
