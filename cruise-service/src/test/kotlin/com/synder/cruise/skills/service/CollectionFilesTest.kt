package com.synder.cruise.skills.service

import java.io.File
import java.nio.file.Files
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/**
 * A collection's files swapped in one step, with the rows that go with them: whatever fails on the way, the collection is
 * left as it was — its link where it pointed, or no link — and nothing of the new files stays behind.
 */
class CollectionFilesTest {
    @TempDir lateinit var tmp: File

    private val library get() = File(tmp, "library").apply { mkdirs() }.toPath()
    private val id = UUID.randomUUID()

    /**
     * A session shows a collection as its link led when it started: the files before stay for it — every revision does, until
     * the library's sweep finds no live run on it ([RevisionJanitor]).
     */
    @Test
    fun `a swap points the link at the new files and keeps the files before it`() {
        CollectionFiles.swap(library, id, prepared("first")) {}
        val first = linked()
        CollectionFiles.swap(library, id, prepared("second")) {}
        val second = linked()

        assertThat(File(library.toFile(), "$id/SKILL.md").readText()).isEqualTo("second")
        assertThat(library.toFile().list()).containsExactlyInAnyOrder(id.toString(), first, second)

        CollectionFiles.swap(library, id, prepared("third")) {}

        assertThat(library.toFile().list()).containsExactlyInAnyOrder(id.toString(), first, second, linked())
        assertThat(File(library.toFile(), "$id/SKILL.md").readText()).isEqualTo("third")
        assertThat(CollectionFiles.inPlace(library, id)).isTrue()
        assertThat(CollectionFiles.revisionOf(library, id)).isEqualTo(linked())
    }

    @Test
    fun `when the rows cannot be written, the link points where it did and the new files go`() {
        CollectionFiles.swap(library, id, prepared("first")) {}
        val first = Files.readSymbolicLink(library.resolve(id.toString())).toString()

        assertThatThrownBy { CollectionFiles.swap(library, id, prepared("second")) { throw IllegalStateException("the database is down") } }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessage("the database is down")

        assertThat(Files.readSymbolicLink(library.resolve(id.toString())).toString()).isEqualTo(first)
        assertThat(File(library.toFile(), "$id/SKILL.md").readText()).isEqualTo("first")
        assertThat(library.toFile().list()).containsExactlyInAnyOrder(id.toString(), first)
    }

    /** An install, or an update of a collection whose files were gone: no link is left to a revision that is deleted. */
    @Test
    fun `when the rows of a collection with no files cannot be written, no link is left`() {
        assertThatThrownBy { CollectionFiles.swap(library, id, prepared("first")) { throw IllegalStateException("name taken") } }
            .isInstanceOf(IllegalStateException::class.java)

        assertThat(library.toFile().list()).isEmpty()
        assertThat(CollectionFiles.inPlace(library, id)).isFalse()
    }

    /** The revision the collection's link points at. */
    private fun linked() = Files.readSymbolicLink(library.resolve(id.toString())).toString()

    /** A tree prepared in a staging directory, holding a SKILL.md that says [text]. */
    private fun prepared(text: String) =
        File(tmp, "stage-${UUID.randomUUID()}")
            .apply {
                mkdirs()
                File(this, "SKILL.md").writeText(text)
            }.toPath()
}
