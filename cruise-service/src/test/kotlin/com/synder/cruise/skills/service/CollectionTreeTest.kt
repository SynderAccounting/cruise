package com.synder.cruise.skills.service

import java.io.File
import java.nio.file.Files
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/**
 * A fetched collection made fit to keep: its links dropped — never what they point at — its `.git` gone, and its files,
 * bytes and folders within the limits. A tree still being written is measured against them without a change.
 */
class CollectionTreeTest {
    @TempDir lateinit var tmp: File

    private val root get() = File(tmp, "collection")

    @Test
    fun `links are dropped and what they point at stays, and git's own files go`() {
        val outside = File(tmp, "outside").apply { mkdirs() }
        val secret = File(outside, "secret.txt").apply { writeText("keep me") }
        File(root, "own/SKILL.md").apply { parentFile.mkdirs() }.writeText("skill")
        Files.createSymbolicLink(File(root, "own/elsewhere").toPath(), outside.toPath())
        Files.createSymbolicLink(File(root, "own/secret.txt").toPath(), secret.toPath())
        Files.createSymbolicLink(File(root, "relative").toPath(), File("own/SKILL.md").toPath())
        File(root, ".git/objects/ab").apply { mkdirs() }.resolve("cd").writeText("object")
        File(root, "vendored/.git").apply { parentFile.mkdirs() }.writeText("gitdir: ../.git/modules/vendored")

        CollectionTree.prepare(root.toPath(), CollectionLimits(), "The repository")

        assertThat(root.list()).containsExactlyInAnyOrder("own", "vendored")
        assertThat(File(root, "own").list()).containsExactly("SKILL.md")
        assertThat(File(root, "vendored").list()).isEmpty()
        assertThat(secret.readText()).isEqualTo("keep me")
        assertThat(outside.list()).containsExactly("secret.txt")
    }

    @Test
    fun `more files or bytes than a collection holds is refused, saying what is over`() {
        repeat(3) { File(root, "own/file-$it.md").apply { parentFile.mkdirs() }.writeText("12345") }

        assertThatThrownBy { CollectionTree.prepare(root.toPath(), CollectionLimits(maxFiles = 2, maxBytes = 1_000), "The repository") }
            .isInstanceOf(CollectionProblem::class.java)
            .hasMessage("The repository holds more than 2 files: a collection holds 2 at most")
        assertThatThrownBy { CollectionTree.prepare(root.toPath(), CollectionLimits(maxFiles = 10, maxBytes = 14), "The repository") }
            .isInstanceOf(CollectionProblem::class.java)
            .hasMessage("The repository holds more than 14 bytes: a collection holds 14 bytes at most")
    }

    @Test
    fun `more folders, or folders deeper, than a collection holds is refused, empty ones counted too`() {
        repeat(4) { File(root, "own/empty-$it").mkdirs() }
        val deep = File(tmp, "deep").apply { File(this, "a/b/c/d/e").mkdirs() }

        assertThatThrownBy { CollectionTree.prepare(root.toPath(), CollectionLimits(maxFolders = 4), "The repository") }
            .isInstanceOf(CollectionProblem::class.java)
            .hasMessage("The repository holds more than 4 folders: a collection holds 4 at most")
        assertThatThrownBy { CollectionTree.prepare(deep.toPath(), CollectionLimits(maxDepth = 4), "The repository") }
            .isInstanceOf(CollectionProblem::class.java)
            .hasMessage("The repository nests folders more than 4 deep: a collection's folders are 4 deep at most")
    }

    /** What a watch on a clone reads while git writes: nothing is changed, and git's own bytes count apart from the files. */
    @Test
    fun `a tree being written is measured without a change, git's own bytes apart from its files`() {
        File(root, ".git/objects/pack").mkdirs()
        val pack = File(root, ".git/objects/pack/tmp_pack_1").apply { writeBytes(ByteArray(30)) }
        File(root, "own/SKILL.md").apply { parentFile.mkdirs() }.writeText("12345")
        val limits = CollectionLimits(maxBytes = 20)

        assertThat(CollectionTree.pastLimits(root.toPath(), limits, "The repository"))
            .isEqualTo("The repository is larger than 20 bytes: a collection holds 20 bytes at most")
        pack.writeBytes(ByteArray(10))
        assertThat(CollectionTree.pastLimits(root.toPath(), limits, "The repository")).isNull()
        File(root, "own/more.md").writeText("1234567890123456")
        assertThat(CollectionTree.pastLimits(root.toPath(), limits, "The repository"))
            .isEqualTo("The repository holds more than 20 bytes: a collection holds 20 bytes at most")
        assertThat(pack).exists()
        assertThat(CollectionTree.pastLimits(File(tmp, "not-cloned-yet").toPath(), limits, "The repository")).isNull()
    }
}
