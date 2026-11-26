package com.synder.cruise.delivery.service

import com.synder.cruise.dashboard.service.DashboardAggregator
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.tenancy.AsSeedProject
import java.time.Instant
import java.time.LocalDate
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.data.domain.PageRequest
import org.springframework.test.context.ActiveProfiles

/**
 * The list behind a bar of the Dashboard's "Over time": tasks completed on a month's or a week's days, bucketed exactly the
 * way the Dashboard counts them — by completedAt, in UTC — so the list a bar opens has as many rows as the bar says.
 */
@ExtendWith(AsSeedProject::class)
@SpringBootTest
@ActiveProfiles("test")
@Tag("integration")
class DeliveryCompletedMonthFilterIntegrationTest {
    @Autowired lateinit var repository: DeliveryTaskRepository

    private val scope = DeliveryTaskQuery(search = "CMF-")

    @AfterEach
    fun cleanUp() {
        repository.findAll(DeliveryTaskSpecs.of(scope), PageRequest.of(0, 100)).forEach(repository::delete)
    }

    private fun save(
        key: String,
        completedAt: String?,
    ) = repository.save(DeliveryTask(issueKey = key, phase = DeliveryPhase.DONE, completedAt = completedAt?.let(Instant::parse)))

    private fun keys(query: DeliveryTaskQuery): List<String> =
        repository
            .findAll(DeliveryTaskSpecs.of(query), PageRequest.of(0, 100))
            .content
            .map { it.issueKey }
            .sorted()

    @Test
    fun `a month holds its first and last instant in UTC and nothing either side of it`() {
        save("CMF-1", "2026-09-01T00:00:00Z")
        save("CMF-2", "2026-09-30T23:59:59.999Z")
        save("CMF-3", "2026-08-31T23:59:59.999Z")
        save("CMF-4", "2026-10-01T00:00:00Z")
        save("CMF-5", null)

        assertEquals(listOf("CMF-1", "CMF-2"), keys(scope.copy(completedIn = LocalDate.parse("2026-09-01")..LocalDate.parse("2026-09-30"))))
    }

    @Test
    fun `no month leaves the list alone, finished or not`() {
        save("CMF-6", "2026-09-10T12:00:00Z")
        save("CMF-7", null)

        assertEquals(listOf("CMF-6", "CMF-7"), keys(scope))
    }

    @Test
    fun `days hold the first day's first instant and the last day's last, and nothing either side`() {
        save("CMF-13", "2026-09-07T23:59:59.999Z")
        save("CMF-14", "2026-09-01T00:00:00Z")
        save("CMF-15", "2026-08-31T23:59:59.999Z")
        save("CMF-16", "2026-09-08T00:00:00Z")

        assertEquals(listOf("CMF-13", "CMF-14"), keys(scope.copy(completedIn = LocalDate.parse("2026-09-01")..LocalDate.parse("2026-09-07"))))
    }

    @Test
    fun `each month's and each week's list is exactly as long as its bar`() {
        save("CMF-8", "2026-07-15T08:00:00Z")
        save("CMF-9", "2026-08-01T00:00:00Z")
        save("CMF-10", "2026-08-31T23:30:00Z")
        save("CMF-11", "2026-09-02T10:00:00Z")
        save("CMF-12", null)
        val from = LocalDate.parse("2026-07-01")
        val to = LocalDate.parse("2026-09-30")
        // The rows the Dashboard reads — its own query, the task's columns only —, narrowed to this test's tasks.
        val rows =
            repository
                .findRowsByCompletedAtGreaterThanEqualAndCompletedAtLessThan(
                    Instant.parse("2026-07-01T00:00:00Z"),
                    Instant.parse("2026-10-01T00:00:00Z"),
                ).filter { it.issueKey.startsWith("CMF-") }
        val today = LocalDate.parse("2026-11-19")

        assertEquals(listOf("CMF-10", "CMF-11", "CMF-8", "CMF-9"), rows.map { it.issueKey }.sorted())
        listOf(from to to, LocalDate.parse("2026-08-01") to LocalDate.parse("2026-09-15")).forEach { (start, end) ->
            DashboardAggregator.overTime(start, end, today, rows, rows, emptyList()).buckets.forEach { bar ->
                assertEquals(bar.done, keys(scope.copy(completedIn = bar.from..bar.to)).size, "the ${bar.from}–${bar.to} bar")
            }
        }
    }
}
