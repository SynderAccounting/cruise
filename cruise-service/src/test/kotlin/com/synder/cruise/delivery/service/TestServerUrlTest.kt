package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

class TestServerUrlTest {
    /** A pattern with both placeholders. */
    private val pattern = "http://app-{number}.{name}.example.com/"

    @Test
    fun `maps Name-N to the pattern's host with lowercased product`() {
        assertEquals("http://app-1.storefront.example.com/", TestServerUrl.from("Storefront-1", pattern))
    }

    @Test
    fun `lowercases the product and keeps the number`() {
        assertEquals("http://app-12.storefront.example.com/", TestServerUrl.from("STOREFRONT-12", pattern))
    }

    @Test
    fun `trims surrounding whitespace`() {
        assertEquals("http://app-2.storefront.example.com/", TestServerUrl.from("  Storefront-2  ", pattern))
    }

    @Test
    fun `returns null for values that do not match Name-N`() {
        assertNull(TestServerUrl.from("Storefront", pattern))
        assertNull(TestServerUrl.from("Storefront-1a", pattern))
        assertNull(TestServerUrl.from("Store front-1", pattern))
        assertNull(TestServerUrl.from("Storefront-1-staging", pattern))
    }

    @Test
    fun `returns null for null or blank`() {
        assertNull(TestServerUrl.from(null, pattern))
        assertNull(TestServerUrl.from("   ", pattern))
    }

    @Test
    fun `an organization's own pattern places the name and the number where it says`() {
        assertEquals("https://qa-7.storefront.acme.example/", TestServerUrl.from("Storefront-7", "https://qa-{number}.{name}.acme.example/"))
        assertEquals("https://acme.example/servers/7", TestServerUrl.from("Storefront-7", " https://acme.example/servers/{number} "))
    }

    /** No pattern, no address: a test server is no other organization's host. */
    @Test
    fun `with no pattern set there is no test-server address for any label`() {
        assertNull(TestServerUrl.from("Storefront-1", null as String?))
        assertNull(TestServerUrl.from("Storefront-1", ""))
        assertNull(TestServerUrl.from("Storefront-1", "   "))
        val unset = mock(DeliverySettingsResolver::class.java)
        assertNull(TestServerUrl.from("Storefront-1", unset))
    }

    @Test
    fun `the work running now reads its organization's pattern`() {
        val settings = mock(DeliverySettingsResolver::class.java)
        `when`(settings.getString(DeliverySettingKeys.QA_TEST_SERVER_URL, "")).thenReturn(pattern)

        assertEquals("http://app-12.storefront.example.com/", TestServerUrl.from("Storefront-12", settings))
    }

    @Test
    fun `a pattern is saved only as an http address with known placeholders`() {
        val setting = TestServerUrlSetting()

        assertEquals(pattern, setting.validate(DeliverySettingKeys.QA_TEST_SERVER_URL, " $pattern "))
        assertEquals("", setting.validate(DeliverySettingKeys.QA_TEST_SERVER_URL, ""))
        assertEquals("ftp://x", setting.validate("delivery.other", "ftp://x"))
        for ((bad, said) in listOf(
            "app-{number}.{name}.example.com" to "starts with http:// or https://",
            "https://qa-{num}.example.com/" to "takes {name} and {number} only, not {num}",
            "https:///{number}" to "is an address with a host",
        )) {
            val refused = assertThrows<IllegalArgumentException> { setting.validate(DeliverySettingKeys.QA_TEST_SERVER_URL, bad) }
            assertEquals(true, refused.message!!.contains(said), refused.message)
        }
    }
}
