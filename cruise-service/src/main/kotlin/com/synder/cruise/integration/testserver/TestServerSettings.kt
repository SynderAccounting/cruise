package com.synder.cruise.integration.testserver

import com.synder.cruise.integration.IntegrationKeys
import com.synder.cruise.settings.service.SettingValidator
import org.springframework.stereotype.Component

/**
 * The checks the Test Server connection's three own values pass when they are saved: the two paths and the name of the
 * number field ([TestServerClient]). An empty one is left alone — it says the connection is not set up, which the
 * connection's test and Start QA say in words of their own.
 */
@Component
class TestServerSettings : SettingValidator {
    override fun validate(
        key: String,
        value: String,
    ): String {
        val trimmed = value.trim()
        if (trimmed.isEmpty()) return value
        when (key) {
            IntegrationKeys.TEST_SERVER_STATUS_PATH, IntegrationKeys.TEST_SERVER_START_PATH ->
                require(PATH.matches(trimmed)) { "$key is a path on the application, starting with / — such as /api/test-servers/status" }
            IntegrationKeys.TEST_SERVER_NUMBER_FIELD ->
                require(FIELD.matches(trimmed)) { "$key is the name of a JSON field — letters, digits and _ — such as serverNumber" }
            else -> return value
        }
        return trimmed
    }

    private companion object {
        /** A path of its own host: no scheme, no host, no query, no spaces. */
        val PATH = Regex("^/[A-Za-z0-9._~/-]*$")
        val FIELD = Regex("^[A-Za-z_][A-Za-z0-9_]*$")
    }
}
