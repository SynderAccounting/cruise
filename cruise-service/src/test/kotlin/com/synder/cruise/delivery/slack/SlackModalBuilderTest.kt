package com.synder.cruise.delivery.slack

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SlackModalBuilderTest {
    @Test
    fun `builds a create-task view with title, description and start blocks`() {
        val view = SlackModalBuilder.createTaskView(prefillTitle = "Fix export")

        assertEquals("modal", view["type"])
        assertEquals(SlackModalBuilder.CALLBACK_ID, (view["callback_id"]))
        val json =
            com.fasterxml.jackson.databind
                .ObjectMapper()
                .writeValueAsString(view)
        assertTrue(json.contains(SlackModalBuilder.BLOCK_TITLE))
        assertTrue(json.contains(SlackModalBuilder.BLOCK_DESCRIPTION))
        assertTrue(json.contains(SlackModalBuilder.BLOCK_START))
        assertTrue(json.contains("Fix export"))
        assertTrue(json.contains("\"multiline\":true"))
    }
}
