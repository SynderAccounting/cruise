package com.synder.cruise.security.service

import java.nio.file.Path
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** A deleted project's directory is removed only when it is its own, strictly under `{base}/.projects/`. */
class ProjectDeletionDirectoryTest {
    @Test
    fun `a project's own directory under the projects' directory is the one removed`() {
        assertThat(ProjectDeletionService.projectDirectory("/opt/repos/.projects/acme-web", "acme-web"))
            .isEqualTo(Path.of("/opt/repos/.projects/acme-web"))
        assertThat(ProjectDeletionService.projectDirectory("/opt/repos/./.projects/acme-web/", "acme-web"))
            .isEqualTo(Path.of("/opt/repos/.projects/acme-web"))
    }

    @Test
    fun `a key or a path that would escape the projects' directory removes nothing`() {
        val refused =
            listOf(
                "/opt/repos/.projects/acme-web" to "",
                "/opt/repos/.projects/.." to "..",
                "/opt/repos/.projects/acme-web" to "Acme-Web",
                "/opt/repos" to "repos",
                "/opt/repos/acme-web" to "acme-web",
                "/opt/repos/.projects/../acme-web" to "acme-web",
                "/opt/repos/.projects/acme-web/.." to "acme-web",
                "/opt/repos/.projects/acme-web/sub" to "acme-web",
                "/opt/repos/.projects/acme-web2" to "acme-web",
                "/.projects" to "acme-web",
            )

        for ((resolved, key) in refused) {
            assertThat(ProjectDeletionService.projectDirectory(resolved, key)).describedAs("$resolved for '$key'").isNull()
        }
    }
}
