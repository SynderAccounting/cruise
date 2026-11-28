package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantContext
import com.synder.cruise.tenancy.TestTenancy
import java.io.File
import java.time.Duration
import javax.sql.DataSource
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.ActiveProfiles

/**
 * The portal's [GitExecutor] reads its time limit from the settings, and holds git of anyone but the seed organization to the
 * outbound address policy. Both are optional — a hand-built one in a test has neither, falls back to 15 minutes and holds
 * nothing — so this is what shows the bean got them.
 */
@SpringBootTest
@ActiveProfiles("test")
@Tag("integration")
class GitExecutorSettingsIntegrationTest {
    @Autowired lateinit var gitExecutor: GitExecutor

    @Autowired lateinit var settings: DeliverySettingsResolver

    @Autowired lateinit var dataSource: DataSource

    @TempDir lateinit var tmp: File

    private val jdbc by lazy { JdbcTemplate(dataSource) }

    @AfterEach
    fun cleanUp() {
        jdbc.update("DELETE FROM settings WHERE key = ?", DeliverySettingKeys.GIT_TIMEOUT_MINUTES)
        settings.evict()
    }

    @Test
    fun `the time limit of every git command is the one set in the settings`() {
        jdbc.update(
            "INSERT INTO settings (key, value, category, encrypted) VALUES (?, '7', 'DELIVERY_SETTING', false)",
            DeliverySettingKeys.GIT_TIMEOUT_MINUTES,
        )
        settings.evict()

        assertThat(gitExecutor.timeout()).isEqualTo(Duration.ofMinutes(7))
    }

    /** Without the policy injected, another organization's clone of an inner address would simply run. */
    @Test
    fun `git of work that is not the seed organization's is held to the outbound address policy`() {
        val target = File(tmp, "core")

        val refused = TenantContext.run(Tenant.PLATFORM) { gitExecutor.clone("https://10.0.0.5/acme/core.git", target, token = null) }

        assertThat(refused.exitCode).isEqualTo(GitExecutor.REFUSED_EXIT_CODE)
        assertThat(refused.output)
            .isEqualTo("Cruise only reaches public https addresses for work of no organization: 10.0.0.5 is not a public address")
        assertThat(target).doesNotExist()
        assertThat(TenantContext.run(TestTenancy.SEED) { gitExecutor.commandFor(tmp, listOf("fetch", "origin")) })
            .describedAs("the seed organization's command line")
            .containsExactly("fetch", "origin")
    }
}
