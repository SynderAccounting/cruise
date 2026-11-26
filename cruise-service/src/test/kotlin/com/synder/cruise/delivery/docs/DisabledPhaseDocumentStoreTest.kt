package com.synder.cruise.delivery.docs

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * With no AWS configured the store must be inert rather than absent: every caller asks it first and
 * falls through to the worktree and the branch, which is exactly today's behaviour.
 */
class DisabledPhaseDocumentStoreTest {
    private val store = DisabledPhaseDocumentStore()

    @Test
    fun `reports itself disabled`() {
        assertThat(store.enabled()).isFalse()
    }

    @Test
    fun `reads nothing, lists nothing and swallows writes`() {
        store.save("CRUISE-1", "backend", "plan.md", "body")
        store.delete("CRUISE-1", "backend", "plan.md")
        store.deleteAll("CRUISE-1")

        assertThat(store.read("CRUISE-1", "backend", "plan.md")).isNull()
        assertThat(store.list("CRUISE-1", "backend")).isEmpty()
    }
}
