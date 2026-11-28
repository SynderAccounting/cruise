package com.synder.cruise.sources

import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.tenancy.AsSeedProject
import com.synder.cruise.tenancy.SeedTenancy
import javax.sql.DataSource
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.ActiveProfiles

/**
 * The connector sections the tests' organization holds (test-changelog/seed-organization.sql) are the example ones
 * ([ExampleSources]): the unit tests and the tests' database start from the same values, and the portal reads them.
 */
@ExtendWith(AsSeedProject::class)
@SpringBootTest(properties = ["spring.quartz.auto-startup=false"])
@ActiveProfiles("test")
@Tag("integration")
class SeedSourcesIntegrationTest {
    @Autowired lateinit var dataSource: DataSource

    @Autowired lateinit var sources: SourceSettings

    private val mapper = ObjectMapper()

    @Test
    fun `the seed organization's connector sections are the example ones, and the portal reads them`() {
        val jdbc = JdbcTemplate(dataSource)
        for ((key, example) in ExampleSources.values) {
            val stored =
                jdbc.queryForList(
                    "SELECT value FROM settings WHERE key = ? AND (org_id IS NULL OR org_id = ?)",
                    String::class.java,
                    key,
                    SeedTenancy.ORG_ID,
                )
            assertThat(stored).describedAs("rows of $key").hasSize(1)
            assertThat(mapper.readTree(stored.single())).describedAs(key).isEqualTo(mapper.readTree(example))
        }
        assertThat(sources.confluenceSection()).describedAs("a section read through the portal's own reader").isNotNull()
    }
}
