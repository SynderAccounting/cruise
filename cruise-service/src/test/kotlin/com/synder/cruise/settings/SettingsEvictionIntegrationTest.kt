package com.synder.cruise.settings

import com.synder.cruise.delivery.config.DeliveryScheduleManager
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.settings.dto.SettingEntryRequest
import com.synder.cruise.settings.dto.UpdateSettingsRequest
import com.synder.cruise.settings.repository.SettingsRepository
import com.synder.cruise.settings.service.SettingsService
import java.util.UUID
import java.util.concurrent.Executors
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.quartz.Scheduler
import org.quartz.SimpleTrigger
import org.quartz.TriggerKey
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.http.HttpStatus
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.test.context.ActiveProfiles
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import org.springframework.web.server.ResponseStatusException

/** Two server settings no changelog seeds: the test adds them, and deletes them again. */
private const val TURN_TIMEOUT = DeliverySettingKeys.CHAT_TURN_TIMEOUT_MINUTES
private const val REFRESH_INTERVAL = DeliverySettingKeys.REPO_REFRESH_INTERVAL_MS

/** A saved setting reaches its readers once it is committed — and a job its new cadence. */
@SpringBootTest(properties = ["spring.quartz.auto-startup=false"])
@ActiveProfiles("test")
@Tag("integration")
class SettingsEvictionIntegrationTest {
    @Autowired lateinit var settingsService: SettingsService

    @Autowired lateinit var repository: SettingsRepository

    @Autowired lateinit var resolver: DeliverySettingsResolver

    @Autowired lateinit var transactions: PlatformTransactionManager

    @Autowired lateinit var scheduler: Scheduler

    @Autowired lateinit var schedules: DeliveryScheduleManager

    @BeforeEach
    fun asThePlatformAdmin() {
        SecurityContextHolder.getContext().authentication =
            UsernamePasswordAuthenticationToken("root@acme.example", null, listOf(SimpleGrantedAuthority("ROLE_ADMIN")))
    }

    @AfterEach
    fun tearDown() {
        // The admin panel deletes no server row: the test's go here, and what was read and scheduled from them with them.
        listOf(TURN_TIMEOUT, REFRESH_INTERVAL).forEach { key -> repository.deleteAll(repository.findAllByKey(key)) }
        resolver.evict()
        schedules.reschedule(REFRESH_INTERVAL)
        SecurityContextHolder.clearContext()
    }

    /**
     * Another request reads the setting while a change to it is not committed yet: it sees the old row and caches it. The
     * cache is emptied after the commit, not before it, so the change is what everyone reads from then on.
     */
    @Test
    fun `a read during a change does not keep the old value once the change is committed`() {
        val id = UUID.fromString(settingsService.putPlatform(TURN_TIMEOUT, SettingEntryRequest("7")).id)
        assertThat(resolver.getInt(TURN_TIMEOUT, 0)).isEqualTo(7)

        TransactionTemplate(transactions).executeWithoutResult {
            settingsService.updatePlatformRow(id, UpdateSettingsRequest(value = "8"))
            val elsewhere = Executors.newSingleThreadExecutor()
            try {
                assertThat(elsewhere.submit<Int> { resolver.getInt(TURN_TIMEOUT, 0) }.get()).isEqualTo(7)
            } finally {
                elsewhere.shutdown()
            }
        }

        assertThat(resolver.getInt(TURN_TIMEOUT, 0)).isEqualTo(8)
    }

    @Test
    fun `saving the repositories' refresh interval reschedules its job`() {
        settingsService.putPlatform(REFRESH_INTERVAL, SettingEntryRequest("2400000"))

        assertThat(refreshInterval()).isEqualTo(2_400_000L)
    }

    /**
     * An interval that is no positive number used to be committed, and then to stop the next start: Quartz refuses it, and
     * so the portal. The platform admin panel refuses it by key and by row alike, and the job keeps its cadence.
     */
    @Test
    fun `an interval that is no positive number is refused by both of the admin panel's writes`() {
        val bad = listOf("-1", "0", "soon")
        for (value in bad) {
            refused { settingsService.putPlatform(REFRESH_INTERVAL, SettingEntryRequest(value)) }
        }
        assertThat(repository.findAllByKey(REFRESH_INTERVAL)).isEmpty()

        val id = UUID.fromString(settingsService.putPlatform(REFRESH_INTERVAL, SettingEntryRequest(" 2400000 ")).id)
        for (value in bad) {
            refused { settingsService.updatePlatformRow(id, UpdateSettingsRequest(value = value)) }
            refused { settingsService.putPlatform(REFRESH_INTERVAL, SettingEntryRequest(value)) }
        }

        assertThat(repository.findById(id).get().value).isEqualTo("2400000")
        assertThat(refreshInterval()).isEqualTo(2_400_000L)
    }

    private fun refused(save: () -> Any) =
        assertThatThrownBy { save() }
            .isInstanceOfSatisfying(ResponseStatusException::class.java) { assertThat(it.statusCode).isEqualTo(HttpStatus.UNPROCESSABLE_CONTENT) }

    private fun refreshInterval(): Long {
        val trigger = scheduler.getTrigger(TriggerKey.triggerKey(DeliveryScheduleManager.REPO_REFRESH_JOB_KEY.name, DeliveryScheduleManager.GROUP))
        return (trigger as SimpleTrigger).repeatInterval
    }
}
