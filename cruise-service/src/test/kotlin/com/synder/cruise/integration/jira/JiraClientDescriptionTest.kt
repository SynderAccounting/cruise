package com.synder.cruise.integration.jira

import com.fasterxml.jackson.databind.ObjectMapper
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class JiraClientDescriptionTest {
    private val mapper = ObjectMapper()

    @Test
    fun `parseDescription flattens an ADF paragraph`() {
        val adf =
            """{"type":"doc","version":1,"content":[
              {"type":"paragraph","content":[{"type":"text","text":"Steps: click X, see crash"}]}]}"""
        assertEquals("Steps: click X, see crash", JiraClient.parseDescription(mapper.readTree(adf)))
    }

    @Test
    fun `parseDescription flattens nested list items`() {
        val adf =
            """{"type":"doc","content":[
              {"type":"bulletList","content":[
                {"type":"listItem","content":[{"type":"paragraph","content":[{"type":"text","text":"open export"}]}]},
                {"type":"listItem","content":[{"type":"paragraph","content":[{"type":"text","text":"crash"}]}]}]}]}"""
        assertEquals("open export crash", JiraClient.parseDescription(mapper.readTree(adf)))
    }

    @Test
    fun `parseDescription returns null for null, missing, and blank`() {
        assertNull(JiraClient.parseDescription(null))
        assertNull(JiraClient.parseDescription(mapper.readTree("null")))
        assertNull(JiraClient.parseDescription(mapper.readTree(""""   """")))
    }
}
