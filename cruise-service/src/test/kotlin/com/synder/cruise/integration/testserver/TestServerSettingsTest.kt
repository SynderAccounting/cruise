package com.synder.cruise.integration.testserver

import com.synder.cruise.integration.IntegrationKeys
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

class TestServerSettingsTest {
    private val settings = TestServerSettings()

    @Test
    fun `a path is one of the application's own, and is saved trimmed`() {
        for (key in listOf(IntegrationKeys.TEST_SERVER_STATUS_PATH, IntegrationKeys.TEST_SERVER_START_PATH)) {
            assertThat(settings.validate(key, " /qa/servers/status ")).isEqualTo("/qa/servers/status")
            for (bad in listOf("qa/servers", "https://elsewhere.example/qa", "/qa?x=1", "/qa servers", "//elsewhere.example@x")) {
                assertThatThrownBy { settings.validate(key, bad) }
                    .describedAs(bad)
                    .isInstanceOf(IllegalArgumentException::class.java)
                    .hasMessageStartingWith("$key is a path on the application, starting with /")
            }
        }
    }

    @Test
    fun `the number field is the name of a JSON field`() {
        assertThat(settings.validate(IntegrationKeys.TEST_SERVER_NUMBER_FIELD, " serverNo ")).isEqualTo("serverNo")
        for (bad in listOf("server no", "1st", "server-no", "a.b", "\"x\"")) {
            assertThatThrownBy { settings.validate(IntegrationKeys.TEST_SERVER_NUMBER_FIELD, bad) }
                .describedAs(bad)
                .hasMessageStartingWith("${IntegrationKeys.TEST_SERVER_NUMBER_FIELD} is the name of a JSON field")
        }
    }

    @Test
    fun `an empty value and every other key pass as they are`() {
        assertThat(settings.validate(IntegrationKeys.TEST_SERVER_STATUS_PATH, "")).isEmpty()
        assertThat(settings.validate(IntegrationKeys.TEST_SERVER_NUMBER_FIELD, "  ")).isEqualTo("  ")
        assertThat(settings.validate(IntegrationKeys.TEST_SERVER_BASE_URL, "not a path")).isEqualTo("not a path")
    }
}
