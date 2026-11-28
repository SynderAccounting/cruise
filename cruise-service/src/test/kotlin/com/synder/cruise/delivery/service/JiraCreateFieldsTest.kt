package com.synder.cruise.delivery.service

import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

class JiraCreateFieldsTest {
    private fun withSetting(json: String): JiraCreateFields {
        val settings = mock(DeliverySettingsResolver::class.java)
        `when`(settings.getString(DeliverySettingKeys.JIRA_CREATE_DEFAULTS, "")).thenReturn(json)
        return JiraCreateFields(settings, ObjectMapper())
    }

    private val descriptorJson =
        """{"customfield_10003":{"label":"Score","type":"number","required":true},
           |"customfield_10004":{"label":"Team Effort","type":"select","required":true,"options":["Low","High"]},
           |"customfield_10005":{"label":"Affected Projects","type":"repos","required":false}}
        """.trimMargin()

    @Test
    fun `parses descriptors in declared order`() {
        val d = withSetting(descriptorJson).descriptors()
        assertEquals(listOf("customfield_10003", "customfield_10004", "customfield_10005"), d.map { it.fieldId })
        assertEquals(JiraFieldType.NUMBER, d[0].type)
        assertEquals(JiraFieldType.SELECT, d[1].type)
        assertEquals(listOf("Low", "High"), d[1].options)
        assertEquals(JiraFieldType.REPOS, d[2].type)
    }

    @Test
    fun `parses legacy bare values with inferred types`() {
        val d = withSetting("""{"customfield_10003":1,"customfield_10004":{"value":"Medium"}}""").descriptors()
        assertEquals(JiraFieldType.NUMBER, d[0].type)
        assertEquals(1L, d[0].default)
        assertEquals(JiraFieldType.SELECT, d[1].type)
        assertEquals("Medium", d[1].default)
    }

    @Test
    fun `serialize wraps by type`() {
        val f = withSetting(descriptorJson)
        val d = f.descriptors()
        assertEquals(3L, f.serialize(d[0], 3))
        assertEquals(mapOf("value" to "High"), f.serialize(d[1], "High"))
        assertEquals(listOf(mapOf("value" to "web")), f.serialize(d[2], listOf("web")))
        assertNull(f.serialize(d[1], ""))
    }

    @Test
    fun `parses an explicit descriptor default`() {
        val d = withSetting("""{"customfield_10003":{"label":"Score","type":"number","default":3}}""").descriptors()
        assertEquals(3L, d[0].default)
    }

    @Test
    fun `resolve fills repos from fallback and merges submitted over default`() {
        val f = withSetting(descriptorJson)
        val out = f.resolve(mapOf("customfield_10003" to 5, "customfield_10004" to "Low"), listOf("backend", "web"))
        assertEquals(5L, out["customfield_10003"])
        assertEquals(mapOf("value" to "Low"), out["customfield_10004"])
        assertEquals(listOf(mapOf("value" to "backend"), mapOf("value" to "web")), out["customfield_10005"])
    }

    @Test
    fun `resolve throws when a required field is empty`() {
        val f = withSetting(descriptorJson)
        assertThrows(IllegalArgumentException::class.java) {
            f.resolve(mapOf("customfield_10003" to 5), listOf("backend")) // Team Effort missing
        }
    }
}
