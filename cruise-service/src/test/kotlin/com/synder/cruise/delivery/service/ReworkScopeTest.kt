package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.shared.jpa.BaseEntity
import java.util.UUID
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Turning what the API received into the CSV stored on the task — and refusing what it cannot mean. */
class ReworkScopeTest {
    private fun task(vararg repos: String): DeliveryTask {
        val t = DeliveryTask(issueKey = "ACME-7", phases = "IMPLEMENT")
        val id = UUID.randomUUID()
        BaseEntity::class.java
            .getDeclaredField("id")
            .apply { isAccessible = true }
            .set(t, id)
        repos.forEach { t.repoTargets.add(DeliveryRepoTarget(taskId = id, repo = it, branch = "b")) }
        return t
    }

    @Test
    fun `null and empty mean all repositories`() {
        val t = task("backend", "listener")
        assertNull(resolveReworkScope(t, null, "backend"))
        assertNull(resolveReworkScope(t, emptyList(), "backend"))
        assertNull(resolveReworkScope(t, listOf("  ", ""), "backend"))
    }

    @Test
    fun `the complete set leaves no scope behind`() {
        val t = task("backend", "listener")
        assertNull(resolveReworkScope(t, listOf("listener", "backend"), "backend"))
    }

    @Test
    fun `a subset becomes a CSV in targetsSorted order`() {
        val t = task("listener", "backend", "web")
        assertEquals("backend,web", resolveReworkScope(t, listOf("web", "backend"), "backend"))
        assertEquals("listener", resolveReworkScope(t, listOf(" listener ", "listener"), "backend"))
    }

    @Test
    fun `a repository that is not on the task is refused by name`() {
        val t = task("backend", "listener")
        val e = assertThrows(IllegalArgumentException::class.java) { resolveReworkScope(t, listOf("backend", "nope"), "backend") }
        assertTrue(e.message!!.contains("nope"))
        assertTrue(e.message!!.contains("ACME-7"))
    }

    @Test
    fun `the log suffix names a scope and stays empty without one`() {
        assertEquals("", reworkScopeSuffix(null))
        assertEquals("", reworkScopeSuffix(" "))
        assertEquals(" (backend, web)", reworkScopeSuffix("backend,web"))
    }

    @Test
    fun `the audit summary says which repositories acted`() {
        val t = task("backend", "listener")
        assertEquals("request changes ACME-7: all repositories", reworkAuditSummary("request changes", t, null))
        assertEquals("request changes ACME-7: backend only", reworkAuditSummary("request changes", t, "backend"))
        assertEquals("full rework ACME-7: backend, listener only", reworkAuditSummary("full rework", t, "backend,listener"))
    }
}
