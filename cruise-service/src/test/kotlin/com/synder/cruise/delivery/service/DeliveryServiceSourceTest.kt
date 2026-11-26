package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.TaskSource
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class DeliveryServiceSourceTest {
    @Test
    fun `DeliveryTask defaults source to JIRA and accepts SLACK`() {
        assertEquals(TaskSource.JIRA, DeliveryTask(issueKey = "ACME-1").source)
        assertEquals(TaskSource.SLACK, DeliveryTask(issueKey = "ACME-2", source = TaskSource.SLACK).source)
    }
}
