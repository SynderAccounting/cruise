package com.synder.cruise.skills.service

import java.io.File
import java.nio.file.Files
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/** A path a marketplace or a plugin's manifest names: written from its root, `./`, and read inside it, through no link. */
class ManifestPathsTest {
    @TempDir lateinit var tmp: File

    @Test
    fun `a path is written from its root and stays inside it`() {
        assertThat(ManifestPaths.inside("./plugins/x")).isEqualTo("plugins/x")
        assertThat(ManifestPaths.inside("./skills/")).isEqualTo("skills")
        assertThat(ManifestPaths.inside("./")).isEqualTo("")
        assertThat(ManifestPaths.inside("formatter", bare = true)).isEqualTo("formatter")
        val refused = listOf("plugins/x", "/etc", "./../x", "./a/../b", "./a//b", "./a\\b", "./a\u0000b", "../x", "", " ")
        for (path in refused) assertThat(ManifestPaths.inside(path)).describedAs(path).isNull()
        assertThat(ManifestPaths.inside("/etc", bare = true)).isNull()
        assertThat(ManifestPaths.inside("a/../../b", bare = true)).isNull()
    }

    @Test
    fun `a folder or file is reached only inside the root and through no link`() {
        val root = File(tmp, "root").apply { File(this, "skills/a").mkdirs() }
        File(root, "skills/a/SKILL.md").writeText("skill")
        val outside = File(tmp, "outside").apply { mkdirs() }
        File(outside, "SKILL.md").writeText("secret")
        Files.createSymbolicLink(File(root, "linked").toPath(), outside.toPath())

        assertThat(ManifestPaths.folderIn(root.toPath(), "skills/a")).isNotNull()
        assertThat(ManifestPaths.fileIn(root.toPath(), "skills/a/SKILL.md")).isNotNull()
        assertThat(ManifestPaths.folderIn(root.toPath(), "linked")).isNull()
        assertThat(ManifestPaths.fileIn(root.toPath(), "linked/SKILL.md")).isNull()
        assertThat(ManifestPaths.fileIn(root.toPath(), "skills/a")).isNull()
        assertThat(ManifestPaths.folderIn(root.toPath(), "skills/b")).isNull()
    }
}
