package com.synder.cruise.tenancy.domain

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class ProjectKeysTest {
    @Test
    fun `a key is lower-case letters, digits and hyphens, with a letter or a digit at either end, 40 at most`() {
        for (key in listOf("backend", "qa-automation", "q", "2026", "b-importer-2", "a".repeat(40))) {
            assertThat(ProjectKeys.problemWith(key)).describedAs(key).isNull()
        }
        for (key in listOf("QA-Automation", "Backend", "-qa", "qa-", "qa_automation", "qa automation", "qa/web", "", "a".repeat(41))) {
            assertThat(ProjectKeys.problemWith(key)).describedAs(key).isEqualTo(ProjectKeys.FORMAT_PROBLEM)
        }
    }

    /** A request names its project by id before key: a key spelled like an id would name the project with that id. */
    @Test
    fun `a key spelled like a project's id is refused`() {
        assertThat(ProjectKeys.problemWith("3f2a6b1c-0d4e-4f5a-8b6c-7d8e9f0a1b2c")).isEqualTo(ProjectKeys.ID_PROBLEM)
        assertThat(ProjectKeys.problemWith("3f2a6b1c-0d4e-4f5a-8b6c")).isNull()
    }

    @Test
    fun `a new project's directory is its organization's slug and its key`() {
        assertThat(ProjectKeys.storageKey("acme", "qa-automation") { false }).isEqualTo("acme-qa-automation")
    }

    @Test
    fun `a directory another project has gets -2, then -3`() {
        val taken = setOf("acme-web", "acme-web-2")

        assertThat(ProjectKeys.storageKey("acme", "web") { it in taken }).isEqualTo("acme-web-3")
    }

    /** One organization's slug "a-b" with key "c" and another's slug "a" with key "b-c" spell the same name. */
    @Test
    fun `two organizations whose slug and key spell one name get two directories`() {
        val first = ProjectKeys.storageKey("a-b", "c") { false }

        assertThat(ProjectKeys.storageKey("a", "b-c") { it == first }).isEqualTo("a-b-c-2")
    }

    /** 30 + 1 + 36 characters: the 63rd is the key's hyphen, which goes; the second project's "-2" takes two more. */
    @Test
    fun `a long name is cut to 63 characters, with no hyphen left where it was cut`() {
        val slug = "a".repeat(30)
        val key = "b".repeat(31) + "-cdef"

        val name = ProjectKeys.storageKey(slug, key) { false }
        val second = ProjectKeys.storageKey(slug, key) { it == name }

        assertThat(name).isEqualTo("a".repeat(30) + "-" + "b".repeat(31))
        assertThat(second).isEqualTo("a".repeat(30) + "-" + "b".repeat(30) + "-2").hasSize(63)
    }

    @Test
    fun `a slug with characters no directory name takes still gives a directory name of its own`() {
        assertThat(ProjectKeys.storageKey("Acme Corp_", "web") { false }).isEqualTo("acme-corp-web")
        assertThat(ProjectKeys.storageKey("--", "web") { false }).isEqualTo("web")
    }
}
