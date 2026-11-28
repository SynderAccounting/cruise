package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.tenancy.AsSeedProject
import java.sql.Timestamp
import java.time.Instant
import java.time.temporal.ChronoUnit
import javax.sql.DataSource
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.ActiveProfiles

/**
 * `delivery_tasks.start_requested_at`: when the start being prepared for a task was accepted, null once its session
 * started or the start was given up. It is what tells a task whose start is still being prepared from one whose session
 * runs — the card's "Preparing…", the reconciler after a restart — so it has to survive the round trip.
 */
@ExtendWith(AsSeedProject::class)
@SpringBootTest
@ActiveProfiles("test")
@Tag("integration")
class DeliveryTaskStartMarkerIntegrationTest {
    @Autowired lateinit var tasks: DeliveryTaskRepository

    @Autowired lateinit var writer: DeliveryTaskWriter

    @Autowired lateinit var dataSource: DataSource

    private val jdbc by lazy { JdbcTemplate(dataSource) }

    @AfterEach
    fun cleanUp() {
        jdbc.update("DELETE FROM delivery_tasks WHERE issue_key LIKE 'TSM-%'")
    }

    private fun marker(key: String): Instant? =
        jdbc.queryForObject("SELECT start_requested_at FROM delivery_tasks WHERE issue_key = ?", Timestamp::class.java, key)?.toInstant()

    @Test
    fun `the start marker is stored, read back and cleared`() {
        val at = Instant.now().truncatedTo(ChronoUnit.MICROS)
        val id =
            tasks
                .save(
                    DeliveryTask(issueKey = "TSM-1", phase = DeliveryPhase.PLAN, phaseStatus = PhaseStatus.RUNNING).apply {
                        startRequestedAt = at
                    },
                ).id!!

        assertThat(marker("TSM-1")).isEqualTo(at)
        assertThat(writer.update(id) { it.startRequestedAt }).isEqualTo(at)

        writer.update(id) { it.startRequestedAt = null }

        assertThat(marker("TSM-1")).isNull()
    }
}
