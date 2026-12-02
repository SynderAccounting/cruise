package com.synder.cruise.skills.service

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.attribute.PosixFilePermission
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/**
 * An uploaded archive extracted into a directory of the portal's own: its folders and files as they are, a script still
 * executable; never a path outside the directory, a link, or more than the collection's limits.
 */
class SkillArchiveTest {
    @TempDir lateinit var tmp: File

    private val target get() = File(tmp, "out").apply { mkdirs() }

    @Test
    fun `folders and files come out as they are, a script still executable and nothing else made so`() {
        val zip =
            archive(
                ZipFixture()
                    .directory("release-notes")
                    .file("release-notes/SKILL.md", "---\nname: release-notes\n---\n")
                    .executable("release-notes/bin/notes", "#!/bin/sh\necho notes\n")
                    .file("README.md", "# Our skills\n"),
            )

        SkillArchive.extract(zip.toPath(), target.toPath())

        assertThat(File(target, "release-notes/SKILL.md").readText()).isEqualTo("---\nname: release-notes\n---\n")
        assertThat(File(target, "README.md").readText()).isEqualTo("# Our skills\n")
        assertThat(permissions(File(target, "release-notes/bin/notes"))).contains(PosixFilePermission.OWNER_EXECUTE)
        assertThat(permissions(File(target, "README.md"))).doesNotContain(PosixFilePermission.OWNER_EXECUTE)
    }

    @Test
    fun `a link is left out, and so is what a Mac adds to an archive`() {
        val zip =
            archive(
                ZipFixture()
                    .file("own/SKILL.md", "---\nname: own\n---\n")
                    .link("own/secrets", "/etc")
                    .link("own/passwd", "../../../../etc/passwd")
                    .file("__MACOSX/own/._SKILL.md", "resource fork")
                    .file("own/.DS_Store", "finder"),
            )

        SkillArchive.extract(zip.toPath(), target.toPath())

        assertThat(File(target, "own").list()).containsExactly("SKILL.md")
        assertThat(File(target, "__MACOSX")).doesNotExist()
        assertThat(Files.walk(target.toPath()).use { paths -> paths.filter { Files.isSymbolicLink(it) }.count() }).isZero()
    }

    @Test
    fun `a path outside the directory, absolute or with a backslash refuses the archive, naming the entry`() {
        for (unsafe in listOf("../escape.txt", "own/../../escape.txt", "/etc/cron.d/x", "own\\..\\escape.txt", "C:/escape.txt", "own//x")) {
            val dir = File(tmp, "out-${unsafe.hashCode()}").apply { mkdirs() }
            val zip = archive(ZipFixture().file("own/SKILL.md", "ok").file(unsafe, "escaped"), "unsafe-${unsafe.hashCode()}.zip")

            assertThatThrownBy { SkillArchive.extract(zip.toPath(), dir.toPath()) }
                .describedAs(unsafe)
                .isInstanceOf(CollectionProblem::class.java)
                .hasMessageContaining(unsafe)
        }
        assertThat(File(tmp, "escape.txt")).doesNotExist()
    }

    /** The refusal is kept on the collection and in the audit log: an entry's name goes into it as text a message can hold. */
    @Test
    fun `an entry refused for its name is named without its control characters, and no longer than a message holds`() {
        val unsafe = "own/line\nbreak-" + "x".repeat(600) + "/../escape.txt"
        val zip = archive(ZipFixture().file("own/SKILL.md", "ok").file(unsafe, "escaped"))

        assertThatThrownBy { SkillArchive.extract(zip.toPath(), File(tmp, "out").apply { mkdirs() }.toPath()) }
            .isInstanceOfSatisfying(CollectionProblem::class.java) { problem ->
                assertThat(problem.message).contains("own/linebreak-xxx").doesNotContain("\n")
                assertThat(problem.message.orEmpty().length).isLessThan(300)
            }
    }

    @Test
    fun `more files or bytes than a collection may hold refuse the archive`() {
        val many = ZipFixture().apply { repeat(4) { file("own/file-$it.md", "x") } }
        val large = ZipFixture().file("own/big.bin", "y".repeat(2_000))

        assertThatThrownBy {
            SkillArchive.extract(
                archive(many, "many.zip").toPath(),
                target.toPath(),
                CollectionLimits(maxFiles = 3, maxBytes = 1_000_000),
            )
        }.isInstanceOf(CollectionProblem::class.java)
            .hasMessage("The archive holds more than 3 files: a collection holds 3 at most")
        assertThatThrownBy {
            SkillArchive.extract(
                archive(large, "large.zip").toPath(),
                File(tmp, "large")
                    .apply {
                        mkdirs()
                    }.toPath(),
                CollectionLimits(maxFiles = 10, maxBytes = 1_000),
            )
        }.isInstanceOf(CollectionProblem::class.java)
            .hasMessage("The archive unpacks to more than 1000 bytes: a collection holds 1000 bytes at most")
    }

    /** A folder costs the disk as a file does: a small archive of empty folders could otherwise fill it. */
    @Test
    fun `more folders, or folders deeper, than a collection may hold refuse the archive before they are made`() {
        val folders = ZipFixture().apply { repeat(4) { directory("own/empty-$it") } }.file("own/SKILL.md", "x")
        val deep = ZipFixture().file("a/b/c/d/e/SKILL.md", "x")
        val shallow = File(tmp, "shallow").apply { mkdirs() }

        assertThatThrownBy { SkillArchive.extract(archive(folders, "folders.zip").toPath(), shallow.toPath(), CollectionLimits(maxFolders = 4)) }
            .isInstanceOf(CollectionProblem::class.java)
            .hasMessage("The archive holds more than 4 folders: a collection holds 4 at most")
        assertThat(File(shallow, "own").list().orEmpty().size).isLessThanOrEqualTo(3)
        assertThatThrownBy { SkillArchive.extract(archive(deep, "deep.zip").toPath(), target.toPath(), CollectionLimits(maxDepth = 4)) }
            .isInstanceOf(CollectionProblem::class.java)
            .hasMessage("The archive nests folders more than 4 deep: a collection's folders are 4 deep at most")
        assertThat(File(target, "a")).doesNotExist()
    }

    @Test
    fun `a file that is no zip archive says so`() {
        val text = File(tmp, "notes.zip").apply { writeText("just some text") }

        assertThatThrownBy { SkillArchive.extract(text.toPath(), target.toPath()) }
            .isInstanceOf(CollectionProblem::class.java)
            .hasMessage("The file is not a zip archive that can be read")
    }

    /** A refusal names an entry as the archive does: never the server's folder it was unpacked into. */
    @Test
    fun `an entry held twice, as a file and a folder, is named from the archive's root`() {
        val twice = archive(ZipFixture().file("notes/guide", "a file").file("notes/guide/more.md", "under it"))

        assertThatThrownBy { SkillArchive.extract(twice.toPath(), target.toPath()) }
            .isInstanceOf(CollectionProblem::class.java)
            .hasMessage("The archive holds notes/guide twice, or as a file and a folder: nothing was installed")
            .satisfies({ assertThat(it.message).doesNotContain(tmp.absolutePath) })
    }

    /** A Zip64 end record's sizes are unsigned: read as negative, they are past any archive, and the archive is no zip. */
    @Test
    fun `a central directory said to start or end past any archive is no zip`() {
        val broken = File(tmp, "broken.zip").apply { writeBytes(zip64Naming(offset = 0, size = -1)) }
        val before = File(tmp, "before.zip").apply { writeBytes(zip64Naming(offset = Long.MIN_VALUE, size = 0)) }

        for (file in listOf(broken, before)) {
            assertThatThrownBy { SkillArchive.extract(file.toPath(), target.toPath()) }
                .describedAs(file.name)
                .isInstanceOf(CollectionProblem::class.java)
                .hasMessage(SkillArchive.NOT_A_ZIP)
        }
    }

    /** An archive of no entries whose Zip64 end record names its central directory at [offset], [size] bytes long. */
    private fun zip64Naming(
        offset: Long,
        size: Long,
    ): ByteArray {
        val buffer = ByteBuffer.allocate(56 + 20 + 22).order(ByteOrder.LITTLE_ENDIAN)
        buffer
            .putInt(0x06064b50)
            .putLong(44)
            .putShort(45)
            .putShort(45)
            .putInt(0)
            .putInt(0)
            .putLong(0)
            .putLong(0)
        buffer.putLong(size).putLong(offset)
        buffer
            .putInt(0x07064b50)
            .putInt(0)
            .putLong(0)
            .putInt(1)
        buffer
            .putInt(0x06054b50)
            .putShort(0)
            .putShort(0)
            .putShort(-1)
            .putShort(-1)
            .putInt(-1)
            .putInt(-1)
            .putShort(0)
        return buffer.array()
    }

    private fun archive(
        fixture: ZipFixture,
        name: String = "skills.zip",
    ): File = File(tmp, name).apply { writeBytes(fixture.bytes()) }

    private fun permissions(file: File) = Files.getPosixFilePermissions(file.toPath(), LinkOption.NOFOLLOW_LINKS)
}
