package com.synder.cruise.delivery.needshuman

import com.synder.cruise.delivery.needshuman.service.CountedFiles
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** What the growth guard counts: a pull request's files but those the project's patterns leave out, each once. */
class CountedFilesTest {
    @Test
    fun `a name, or one with a star, leaves those files out in every folder`() {
        val counted = CountedFiles(listOf("*.lock", "go.sum"))

        assertThat(counted.of(listOf("yarn.lock", "web/Gemfile.lock", "api/go.sum", "src/go.summary.kt", "src/lock.kt")))
            .containsExactly("src/go.summary.kt", "src/lock.kt")
    }

    @Test
    fun `a pattern ending in a slash leaves out everything in such a folder, at any depth`() {
        val counted = CountedFiles(listOf("migrations/", "db/changelog/"))

        assertThat(
            counted.of(
                listOf(
                    "migrations/001_init.sql",
                    "api/db/migrations/002_memo.sql",
                    "service/src/main/resources/db/changelog/changes/020-memo.xml",
                    "src/mymigrations/Plan.kt",
                    "src/db/changelog.kt",
                ),
            ),
        ).containsExactly("src/db/changelog.kt", "src/mymigrations/Plan.kt")
    }

    @Test
    fun `a leading slash ties a pattern to the repository's root`() {
        val counted = CountedFiles(listOf("/vendor/"))

        assertThat(counted.of(listOf("vendor/lib/a.go", "src/vendor/b.go"))).containsExactly("src/vendor/b.go")
    }

    @Test
    fun `case does not matter`() {
        val counted = CountedFiles(listOf("*.LOCK", "Migrations/"))

        assertThat(counted.of(listOf("yarn.lock", "db/migrations/1.sql", "src/Memo.kt"))).containsExactly("src/Memo.kt")
    }

    @Test
    fun `no patterns count every file, once each`() {
        assertThat(CountedFiles(emptyList()).of(listOf("src/B.kt", "yarn.lock", "src/B.kt"))).containsExactly("src/B.kt", "yarn.lock")
    }

    /** A pattern saved before the setting checked them, or written past it, leaves nothing out rather than everything. */
    @Test
    fun `a pattern the setting refuses leaves nothing out`() {
        assertThat(CountedFiles(listOf("*", "**/", "  ", "*.lock")).of(listOf("src/Memo.kt", "yarn.lock"))).containsExactly("src/Memo.kt")
    }
}
