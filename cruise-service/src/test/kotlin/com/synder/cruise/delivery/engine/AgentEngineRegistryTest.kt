package com.synder.cruise.delivery.engine

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test

class AgentEngineRegistryTest {
    private val claude = ClaudeEngine({}) { "claude" }
    private val codex = CodexEngine { "codex" }
    private val reg = AgentEngineRegistry(listOf(claude, codex))

    @Test
    fun `byId returns the engine`() = assertSame(codex, reg.byId(EngineId.CODEX.id))

    @Test
    fun `byId is null for unknown`() = assertNull(reg.byId("nope"))

    @Test
    fun `all lists every engine`() = assertEquals(2, reg.all().size)
}
