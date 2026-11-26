package com.synder.cruise.delivery.docs

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.doThrow
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`

/**
 * The bean every caller injects. What it must get right: a write reaches every selected store, a read prefers
 * the first one that has the document, and one store being broken does not cost a phase its product.
 */
class RoutingPhaseDocumentStoreTest {
    private val s3: PhaseDocumentStore = mock(PhaseDocumentStore::class.java)
    private val local: PhaseDocumentStore = mock(PhaseDocumentStore::class.java)
    private val targets: DocumentStorageTargets = mock(DocumentStorageTargets::class.java)

    private val store = RoutingPhaseDocumentStore(targets, { s3 }, { local })

    private fun selected(
        s3On: Boolean,
        localOn: Boolean,
    ) {
        `when`(targets.s3()).thenReturn(s3On)
        `when`(targets.local()).thenReturn(localOn)
        `when`(targets.anyContentStore()).thenReturn(s3On || localOn)
    }

    @Test
    fun `with only the branch selected there is no content store at all`() {
        selected(s3On = false, localOn = false)

        assertThat(store.enabled()).isFalse()
        store.save("CRUISE-1", "core", "plan.md", "x")

        verify(s3, never()).save(anyString(), anyString(), anyString(), anyString())
        verify(local, never()).save(anyString(), anyString(), anyString(), anyString())
        assertThat(store.read("CRUISE-1", "core", "plan.md")).isNull()
        assertThat(store.list("CRUISE-1", "core")).isEmpty()
    }

    @Test
    fun `a write reaches every selected store`() {
        selected(s3On = true, localOn = true)

        store.save("CRUISE-1", "core", "plan.md", "the plan")

        verify(s3).save("CRUISE-1", "core", "plan.md", "the plan")
        verify(local).save("CRUISE-1", "core", "plan.md", "the plan")
        assertThat(store.enabled()).isTrue()
    }

    @Test
    fun `one store failing costs nothing while another succeeded`() {
        selected(s3On = true, localOn = true)
        doThrow(RuntimeException("bucket on fire"))
            .`when`(s3)
            .save(anyString(), anyString(), anyString(), anyString())

        store.save("CRUISE-1", "core", "plan.md", "the plan")

        verify(local).save("CRUISE-1", "core", "plan.md", "the plan")
    }

    @Test
    fun `every store failing fails the write`() {
        selected(s3On = true, localOn = true)
        doThrow(RuntimeException("bucket on fire"))
            .`when`(s3)
            .save(anyString(), anyString(), anyString(), anyString())
        doThrow(RuntimeException("disk full"))
            .`when`(local)
            .save(anyString(), anyString(), anyString(), anyString())

        assertThatThrownBy { store.save("CRUISE-1", "core", "plan.md", "the plan") }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("CRUISE-1")
    }

    /**
     * The gap that lost a document in production: `enabled()` answers "a content target is SELECTED", while
     * `selected()` drops a target that cannot be reached. An S3-only setup with incomplete credentials landed
     * between the two — the caller's `enabled()` check passed, the store list came back empty, and the write
     * returned quietly. No exception, no document, and a phase reporting success.
     */
    @Test
    fun `a selected target that cannot be reached fails the write instead of dropping it`() {
        `when`(targets.s3()).thenReturn(true)
        `when`(targets.local()).thenReturn(false)
        `when`(targets.anyContentStore()).thenReturn(true)
        val unusable = RoutingPhaseDocumentStore(targets, { null }, { local })

        assertThatThrownBy { unusable.save("CRUISE-1", "core", "plan.md", "the plan") }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("CRUISE-1/core/plan.md")

        verify(local, never()).save(anyString(), anyString(), anyString(), anyString())
    }

    @Test
    fun `reads prefer S3 and never ask the next store once one answered`() {
        selected(s3On = true, localOn = true)
        `when`(s3.read("CRUISE-1", "core", "plan.md")).thenReturn("from s3")
        `when`(local.read("CRUISE-1", "core", "plan.md")).thenReturn("from disk")

        assertThat(store.read("CRUISE-1", "core", "plan.md")).isEqualTo("from s3")
        verify(local, never()).read(anyString(), anyString(), anyString())
    }

    @Test
    fun `a store with nothing falls through to the next`() {
        selected(s3On = true, localOn = true)
        `when`(s3.read("CRUISE-1", "core", "plan.md")).thenReturn(null)
        `when`(local.read("CRUISE-1", "core", "plan.md")).thenReturn("from disk")

        assertThat(store.read("CRUISE-1", "core", "plan.md")).isEqualTo("from disk")
    }

    @Test
    fun `a read that throws falls through instead of failing the caller`() {
        selected(s3On = true, localOn = true)
        `when`(s3.read("CRUISE-1", "core", "plan.md")).thenThrow(RuntimeException("timeout"))
        `when`(local.read("CRUISE-1", "core", "plan.md")).thenReturn("from disk")

        assertThat(store.read("CRUISE-1", "core", "plan.md")).isEqualTo("from disk")
    }

    @Test
    fun `listing is the union of the selected stores`() {
        selected(s3On = true, localOn = true)
        `when`(s3.list("CRUISE-1", "core")).thenReturn(listOf("plan.md", "research.md"))
        `when`(local.list("CRUISE-1", "core")).thenReturn(listOf("plan.md", "review.md"))

        assertThat(store.list("CRUISE-1", "core")).containsExactly("plan.md", "research.md", "review.md")
    }

    @Test
    fun `deletes reach every selected store and survive one of them failing`() {
        selected(s3On = true, localOn = true)
        doThrow(RuntimeException("nope")).`when`(s3).deleteAll(anyString())

        store.delete("CRUISE-1", "core", "plan.md")
        store.deleteAll("CRUISE-1")

        verify(s3).delete("CRUISE-1", "core", "plan.md")
        verify(local).delete("CRUISE-1", "core", "plan.md")
        verify(local).deleteAll("CRUISE-1")
    }

    @Test
    fun `with no content store selected the portal still keeps its own copy of an external phase's document`() {
        selected(s3On = false, localOn = false)

        store.saveOwnCopy("CRUISE-1", "core", "research.md", "r")

        verify(local).save("CRUISE-1", "core", "research.md", "r")
        verify(s3, never()).save(anyString(), anyString(), anyString(), anyString())
    }

    @Test
    fun `a selected store takes the portal's own copy like any other write`() {
        selected(s3On = true, localOn = false)

        store.saveOwnCopy("CRUISE-1", "core", "research.md", "r")

        verify(s3).save("CRUISE-1", "core", "research.md", "r")
        verify(local, never()).save(anyString(), anyString(), anyString(), anyString())
    }

    @Test
    fun `the portal's own copy is read when no selected store has the document`() {
        selected(s3On = true, localOn = false)
        `when`(local.read("CRUISE-1", "core", "research.md")).thenReturn("kept")
        `when`(local.sourceName()).thenReturn("disk")
        `when`(local.list("CRUISE-1", "core")).thenReturn(listOf("research.md"))

        assertThat(store.readWithSource("CRUISE-1", "core", "research.md")).isEqualTo("kept" to "disk")
        assertThat(store.list("CRUISE-1", "core")).containsExactly("research.md")
    }

    /** S3 taken off the targets with its settings still filled in: nothing is written there, and what it holds is kept. */
    @Test
    fun `S3 no longer selected is the retired store, which the router itself neither writes nor reads`() {
        selected(s3On = false, localOn = true)
        `when`(s3.read("CRUISE-1", "core", "plan.md")).thenReturn("the plan from before the switch")
        `when`(s3.list("CRUISE-1", "core")).thenReturn(listOf("plan.md"))

        store.save("CRUISE-1", "core", "plan.md", "the new plan")

        assertThat(store.retired()).isSameAs(s3)
        verify(s3, never()).save(anyString(), anyString(), anyString(), anyString())
        assertThat(store.read("CRUISE-1", "core", "plan.md")).isNull()
        assertThat(store.list("CRUISE-1", "core")).isEmpty()
    }

    @Test
    fun `there is no retired store while S3 is selected, or when it has no settings to reach it with`() {
        selected(s3On = true, localOn = false)
        assertThat(store.retired()).isNull()

        selected(s3On = false, localOn = true)
        assertThat(RoutingPhaseDocumentStore(targets, { null }, { local }).retired()).isNull()
    }

    /** The retired store is a last resort: settings it cannot be built from cost the readers nothing. */
    @Test
    fun `a retired store that cannot be built is no store, not an error`() {
        selected(s3On = false, localOn = true)
        val broken = RoutingPhaseDocumentStore(targets, { throw IllegalStateException("cannot decrypt the S3 key") }, { local })

        assertThat(broken.retired()).isNull()
        broken.deleteAll("CRUISE-1")

        verify(local).deleteAll("CRUISE-1")
    }

    @Test
    fun `deletes reach the retired store too, or a deleted task's documents would outlive it there`() {
        selected(s3On = false, localOn = true)

        store.delete("CRUISE-1", "core", "plan.md")
        store.deleteAll("CRUISE-1")

        verify(s3).delete("CRUISE-1", "core", "plan.md")
        verify(s3).deleteAll("CRUISE-1")
        verify(local).deleteAll("CRUISE-1")
    }

    @Test
    fun `a delete reaches the portal's own copy too`() {
        selected(s3On = false, localOn = false)

        store.delete("CRUISE-1", "core", "research.md")
        store.deleteAll("CRUISE-1")

        verify(local).delete("CRUISE-1", "core", "research.md")
        verify(local).deleteAll("CRUISE-1")
    }
}
