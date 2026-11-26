package com.synder.cruise.delivery.docs

import java.io.File
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/**
 * A store on the portal's own disk, outside every repository — which is the whole point: inside one, the
 * janitor's `git clean -fd` and the worktree teardown both reach it.
 */
class LocalPhaseDocumentStoreTest {
    @TempDir lateinit var root: File

    private fun store() = LocalPhaseDocumentStore { File(root, ".phase-docs") }

    @Test
    fun `is enabled`() {
        assertThat(store().enabled()).isTrue()
    }

    @Test
    fun `a saved document comes back, under issue key and repo`() {
        val store = store()
        store.save("CRUISE-1", "core", "plan.md", "the plan")

        assertThat(store.read("CRUISE-1", "core", "plan.md")).isEqualTo("the plan")
        assertThat(File(root, ".phase-docs/CRUISE-1/core/plan.md")).exists()
    }

    @Test
    fun `saving twice keeps the second version`() {
        val store = store()
        store.save("CRUISE-1", "core", "plan.md", "first")
        store.save("CRUISE-1", "core", "plan.md", "second")

        assertThat(store.read("CRUISE-1", "core", "plan.md")).isEqualTo("second")
    }

    @Test
    fun `a document that was never stored reads as null, not as an error`() {
        assertThat(store().read("CRUISE-1", "core", "plan.md")).isNull()
    }

    @Test
    fun `listing returns file names for that repo only`() {
        val store = store()
        store.save("CRUISE-1", "core", "plan.md", "x")
        store.save("CRUISE-1", "core", "research.md", "y")
        store.save("CRUISE-1", "accounting", "plan.md", "z")

        assertThat(store.list("CRUISE-1", "core")).containsExactlyInAnyOrder("plan.md", "research.md")
        assertThat(store.list("CRUISE-1", "accounting")).containsExactly("plan.md")
        assertThat(store.list("CRUISE-2", "core")).isEmpty()
    }

    @Test
    fun `delete removes one document and leaves its siblings`() {
        val store = store()
        store.save("CRUISE-1", "core", "plan.md", "x")
        store.save("CRUISE-1", "core", "research.md", "y")

        store.delete("CRUISE-1", "core", "plan.md")

        assertThat(store.read("CRUISE-1", "core", "plan.md")).isNull()
        assertThat(store.read("CRUISE-1", "core", "research.md")).isEqualTo("y")
    }

    @Test
    fun `deleting a whole task removes every repository's documents`() {
        val store = store()
        store.save("CRUISE-1", "core", "plan.md", "x")
        store.save("CRUISE-1", "accounting", "plan.md", "y")
        store.save("CRUISE-2", "core", "plan.md", "keep me")

        store.deleteAll("CRUISE-1")

        assertThat(store.list("CRUISE-1", "core")).isEmpty()
        assertThat(store.list("CRUISE-1", "accounting")).isEmpty()
        assertThat(store.read("CRUISE-2", "core", "plan.md")).isEqualTo("keep me")
    }

    @Test
    fun `deleting what is not there is not an error`() {
        val store = store()
        store.delete("CRUISE-1", "core", "plan.md")
        store.deleteAll("CRUISE-1")
    }

    @Test
    fun `a document in a folder below the repository is stored there, and is not one of the repository's own`() {
        val store = store()
        store.save("CRUISE-1", "core", "plan.md", "the plan")
        store.save("CRUISE-1", "core", "ACME-2/fix-report.md", "the report")

        assertThat(store.read("CRUISE-1", "core", "ACME-2/fix-report.md")).isEqualTo("the report")
        assertThat(File(root, ".phase-docs/CRUISE-1/core/ACME-2/fix-report.md")).exists()
        assertThat(store.list("CRUISE-1", "core")).containsExactly("plan.md")
    }

    @Test
    fun `deleting a whole task takes the documents in folders below its repositories too`() {
        val store = store()
        store.save("CRUISE-1", "core", "ACME-2/fix-report.md", "the report")

        store.deleteAll("CRUISE-1")

        assertThat(store.read("CRUISE-1", "core", "ACME-2/fix-report.md")).isNull()
        assertThat(File(root, ".phase-docs/CRUISE-1")).doesNotExist()
    }

    @Test
    fun `a folder that could escape the repository is refused`() {
        val store = store()
        assertThatThrownBy { store.save("CRUISE-1", "core", "ACME-2/../../x.md", "x") }
            .isInstanceOf(IllegalArgumentException::class.java)
        assertThatThrownBy { store.save("CRUISE-1", "core", "ACME-2//fix-report.md", "x") }
            .isInstanceOf(IllegalArgumentException::class.java)
        // "." would land the document among the repository's own files, where list() shows it as a phase document.
        assertThatThrownBy { store.save("CRUISE-1", "core", "./x.md", "x") }
            .isInstanceOf(IllegalArgumentException::class.java)

        assertThat(File(root, ".phase-docs/CRUISE-1/x.md")).doesNotExist()
        assertThat(File(root, ".phase-docs/CRUISE-1/core/x.md")).doesNotExist()
    }

    @Test
    fun `a segment that could escape the root is refused`() {
        val store = store()
        assertThatThrownBy { store.save("CRUISE-1", "core", "../../etc/passwd", "x") }
            .isInstanceOf(IllegalArgumentException::class.java)
        assertThatThrownBy { store.read("..", "core", "plan.md") }
            .isInstanceOf(IllegalArgumentException::class.java)
        assertThatThrownBy { store.list("CRUISE-1", "") }
            .isInstanceOf(IllegalArgumentException::class.java)

        assertThat(File(root, "etc/passwd")).doesNotExist()
    }
}
