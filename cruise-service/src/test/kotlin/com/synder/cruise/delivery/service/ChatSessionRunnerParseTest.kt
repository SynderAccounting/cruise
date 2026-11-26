package com.synder.cruise.delivery.service

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ChatSessionRunnerParseTest {
    private val parser = ChatSessionRunner.Parser()

    @Test
    fun `assistant text line yields streamable + persistable text`() {
        val line = """{"type":"assistant","message":{"content":[{"type":"text","text":"Hello there"}]}}"""
        val parsed = parser.parseLine(line)
        assertEquals("Hello there", parsed.assistantText)
        assertNull(parsed.toolIndicator)
        assertEquals(false, parsed.done)
    }

    @Test
    fun `tool_use line yields a compact indicator and no persistable text`() {
        val line = """{"type":"assistant","message":{"content":[{"type":"tool_use","name":"Grep","input":{"pattern":"foo"}}]}}"""
        val parsed = parser.parseLine(line)
        assertNull(parsed.assistantText)
        assertTrue(parsed.toolIndicator!!.contains("Grep"))
        assertTrue(parsed.toolIndicator!!.contains("foo"))
    }

    @Test
    fun `result line marks done`() {
        val line = """{"type":"result","subtype":"success","result":"final"}"""
        val parsed = parser.parseLine(line)
        assertEquals(true, parsed.done)
        assertNull(parsed.assistantText)
    }

    @Test
    fun `system init and non-json lines are ignored`() {
        assertNull(parser.parseLine("""{"type":"system","subtype":"init"}""").assistantText)
        val garbage = parser.parseLine("not json at all")
        assertNull(garbage.assistantText)
        assertNull(garbage.toolIndicator)
        assertEquals(false, garbage.done)
    }
}
