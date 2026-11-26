package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.tenancy.AsSeedProject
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
 * The list's ORDER BY runs in SQL (the page is sliced there), and the enum columns are ordered through a
 * CASE expression — exactly the kind of Criteria construct that only a real database can vouch for.
 */
@ExtendWith(AsSeedProject::class)
@SpringBootTest
@ActiveProfiles("test")
@Tag("integration")
class DeliveryPageSortIntegrationTest {
    @Autowired lateinit var repository: DeliveryTaskRepository

    /** Every task this test creates carries the SORT- prefix; the query below scopes to it, cleanup deletes it. */
    private val query = DeliveryTaskQuery(search = "SORT-")

    @AfterEach
    fun cleanUp() {
        repository.findAll(DeliveryTaskSpecs.of(query), PageRequest.of(0, 100)).forEach(repository::delete)
    }

    private fun save(
        key: String,
        phase: DeliveryPhase = DeliveryPhase.RESEARCH,
        status: PhaseStatus = PhaseStatus.PENDING,
        assignee: String? = null,
    ): DeliveryTask = repository.save(DeliveryTask(issueKey = key, phase = phase, phaseStatus = status, assignee = assignee))

    private fun keys(sort: DeliveryTaskSort): List<String> =
        repository.findAll(DeliveryTaskSpecs.of(query, sort), PageRequest.of(0, 100)).content.map { it.issueKey }

    @Test
    fun `phase sorts in pipeline order, not alphabetically`() {
        save("SORT-QA", phase = DeliveryPhase.TESTING)
        save("SORT-RES", phase = DeliveryPhase.RESEARCH)
        save("SORT-REV", phase = DeliveryPhase.REVIEW)

        // Alphabetically QA < RESEARCH < REVIEW — the pipeline says otherwise.
        assertEquals(listOf("SORT-RES", "SORT-REV", "SORT-QA"), keys(DeliveryTaskSort(DeliverySortKey.PHASE, ascending = true)))
        assertEquals(listOf("SORT-QA", "SORT-REV", "SORT-RES"), keys(DeliveryTaskSort(DeliverySortKey.PHASE, ascending = false)))
    }

    @Test
    fun `status sorts in lifecycle order, not alphabetically`() {
        save("SORT-DONE", status = PhaseStatus.COMPLETED)
        save("SORT-WAIT", status = PhaseStatus.WAITING_APPROVAL)
        save("SORT-PEND", status = PhaseStatus.PENDING)

        // Alphabetically COMPLETED comes first; the lifecycle starts at PENDING.
        assertEquals(
            listOf("SORT-PEND", "SORT-WAIT", "SORT-DONE"),
            keys(DeliveryTaskSort(DeliverySortKey.STATUS, ascending = true)),
        )
    }

    @Test
    fun `assignee sorts case-insensitively and the unassigned go last`() {
        save("SORT-B", assignee = "Boris")
        save("SORT-A", assignee = "anna")
        save("SORT-N", assignee = null)

        // In byte order "Boris" beats "anna" — only lower() puts them right; nulls must not float to the top.
        assertEquals(listOf("SORT-A", "SORT-B", "SORT-N"), keys(DeliveryTaskSort(DeliverySortKey.ASSIGNEE, ascending = true)))
    }

    @Test
    fun `the default order is newest first`() {
        save("SORT-OLD")
        Thread.sleep(5) // createdAt comes from auditing; two saves in the same instant would tie
        save("SORT-NEW")

        assertEquals(listOf("SORT-NEW", "SORT-OLD"), keys(DeliveryTaskSort()))
    }
}
