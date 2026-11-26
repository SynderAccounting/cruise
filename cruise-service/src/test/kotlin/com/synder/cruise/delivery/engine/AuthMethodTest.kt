package com.synder.cruise.delivery.engine

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class AuthMethodTest {
    @Test
    fun `parses known strings case-insensitively`() {
        assertEquals(AuthMethod.API_KEY, AuthMethod.fromSetting("apiKey"))
        assertEquals(AuthMethod.API_KEY, AuthMethod.fromSetting("API_KEY"))
        assertEquals(AuthMethod.SUBSCRIPTION, AuthMethod.fromSetting("subscription"))
    }

    @Test
    fun `unknown or null falls back to provided default`() {
        assertEquals(AuthMethod.SUBSCRIPTION, AuthMethod.fromSetting(null, AuthMethod.SUBSCRIPTION))
        assertEquals(AuthMethod.API_KEY, AuthMethod.fromSetting("nope", AuthMethod.API_KEY))
    }
}
