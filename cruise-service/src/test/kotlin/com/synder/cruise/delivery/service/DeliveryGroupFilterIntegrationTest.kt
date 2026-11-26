package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.PhaseGroup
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

/** The stage filter: one predicate over the group's phases, combined with the phase filter by AND. */
@ExtendWith(AsSeedProject::class)
@SpringBootTest
@ActiveProfiles("test")
@Tag("integration")
class DeliveryGroupFilterIntegrationTest {
    @Autowired lateinit var repository: DeliveryTaskRepository

    private val scope = DeliveryTaskQuery(search = "GRP-")

    @AfterEach
    fun cleanUp() {
        repository.findAll(DeliveryTaskSpecs.of(scope), PageRequest.of(0, 100)).forEach(repository::delete)
    }

    private fun save(
        key: String,
        phase: DeliveryPhase,
    ) = repository.save(DeliveryTask(issueKey = key, phase = phase))

    private fun keys(query: DeliveryTaskQuery): List<String> =
        repository
            .findAll(DeliveryTaskSpecs.of(query), PageRequest.of(0, 100))
            .content
            .map { it.issueKey }
            .sorted()

    @Test
    fun `the QA stage matches all three of its phases and nothing else`() {
        save("GRP-1", DeliveryPhase.PREPARATION)
        save("GRP-2", DeliveryPhase.TESTING)
        save("GRP-3", DeliveryPhase.TEST_RESULT)
        save("GRP-4", DeliveryPhase.REVIEW)

        assertEquals(listOf("GRP-1", "GRP-2", "GRP-3"), keys(scope.copy(groups = listOf(PhaseGroup.QA))))
    }

    @Test
    fun `stage and phase together narrow to the overlap`() {
        save("GRP-5", DeliveryPhase.PREPARATION)
        save("GRP-6", DeliveryPhase.TESTING)

        assertEquals(
            listOf("GRP-6"),
            keys(scope.copy(groups = listOf(PhaseGroup.QA), phases = listOf(DeliveryPhase.TESTING))),
        )
    }
}
