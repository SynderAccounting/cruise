package com.synder.cruise.delivery.domain

import com.synder.cruise.shared.jpa.BaseEntity
import java.util.UUID
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** The repo scope of a rework run: how the CSV narrows the run, and how it refuses to narrow it to nothing. */
class DeliveryTaskScopeTest {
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
    fun `no scope means every target, in targetsSorted order`() {
        val t = task("listener", "backend", "web")
        assertEquals(listOf("backend", "listener", "web"), t.scopedTargets("backend").map { it.repo })
    }

    @Test
    fun `a subset keeps targetsSorted order regardless of the CSV order`() {
        val t = task("listener", "backend", "web")
        t.reworkRepos = "web,backend"
        assertEquals(listOf("backend", "web"), t.scopedTargets("backend").map { it.repo })
    }

    @Test
    fun `a stale or mistyped scope falls back to every target instead of nothing`() {
        val t = task("backend", "listener")
        t.reworkRepos = "repo-that-left-the-task"
        assertEquals(listOf("backend", "listener"), t.scopedTargets("backend").map { it.repo })
        t.reworkRepos = "   "
        assertEquals(listOf("backend", "listener"), t.scopedTargets("backend").map { it.repo })
    }

    @Test
    fun `currentRepoIndex indexes the scope, not the whole list`() {
        val t = task("backend", "listener", "web")
        t.reworkRepos = "listener,web"
        t.currentRepoIndex = 0
        assertEquals("listener", t.currentTarget("backend")?.repo)
        t.currentRepoIndex = 1
        assertEquals("web", t.currentTarget("backend")?.repo)
        t.currentRepoIndex = 2
        assertNull(t.currentTarget("backend"))
    }

    @Test
    fun `reposCsvToNames reads blank and whitespace as no scope`() {
        assertNull(reposCsvToNames(null))
        assertNull(reposCsvToNames(""))
        assertNull(reposCsvToNames(" , "))
        assertEquals(listOf("a", "b"), reposCsvToNames(" a , b "))
    }
}
