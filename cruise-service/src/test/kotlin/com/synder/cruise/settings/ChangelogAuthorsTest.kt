package com.synder.cruise.settings

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.core.io.support.PathMatchingResourcePatternResolver

/**
 * Every change set of the changelog has the same author. Liquibase tells change sets apart by id, author and file, so one
 * whose author is changed after it ran is, to Liquibase, one that never ran: it would run again on every database that has
 * it.
 */
class ChangelogAuthorsTest {
    private val changelogs =
        PathMatchingResourcePatternResolver()
            .getResources("classpath:db/changelog/**/*.xml")
            .associate { it.url.toString().substringAfter("db/changelog/") to it.inputStream.bufferedReader().use { reader -> reader.readText() } }

    @Test
    fun `every change set has the same author`() {
        val authors = changelogs.values.flatMap { text -> CHANGE_SET.findAll(text).map { it.groupValues[2] } }

        assertThat(authors).describedAs("change sets read: the schema's and the reference data's at the least").hasSizeGreaterThanOrEqualTo(2)
        assertThat(authors.distinct()).describedAs("the authors of the changelog's change sets").hasSize(1)
    }

    private companion object {
        val CHANGE_SET = Regex("""<changeSet\s+id="([^"]+)"\s+author="([^"]+)"""")
    }
}
