package com.synder.cruise.configuration

import com.synder.cruise.tenancy.SeedTenancy
import com.synder.cruise.tenancy.Tenancy
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantContext
import com.synder.cruise.tenancy.TestTenancy
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.ArgumentCaptor
import org.mockito.Mock
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.junit.jupiter.MockitoExtension
import org.springframework.messaging.simp.SimpMessagingTemplate

@ExtendWith(MockitoExtension::class)
class WebSocketEventPublisherTest {
    @Mock
    lateinit var template: SimpMessagingTemplate

    @Test
    fun `publishRepoInitProgress sends to the repo-init topic`() {
        val publisher = WebSocketEventPublisher(template, TestTenancy.single())
        val payload = mapOf("type" to "finished")

        TenantContext.run(TestTenancy.SEED) { publisher.publishRepoInitProgress(payload) }

        val destinationCaptor = ArgumentCaptor.forClass(String::class.java)
        val payloadCaptor = ArgumentCaptor.forClass(Any::class.java)
        verify(template).convertAndSend(destinationCaptor.capture(), payloadCaptor.capture())

        assertEquals(ProjectTopics.repoInit(SeedTenancy.PROJECT_ID), destinationCaptor.value)
        assertEquals(payload, payloadCaptor.value)
    }

    /** Whoever follows a project's topics sees its events alone: each goes under the project the thread works for. */
    @Test
    fun `every event goes to the topic of the project the thread works for`() {
        val publisher = WebSocketEventPublisher(template, TestTenancy.single())
        val acme = Tenant(UUID.randomUUID(), UUID.randomUUID(), "acme-web")
        val task = UUID.randomUUID().toString()
        val chat = UUID.randomUUID().toString()

        TenantContext.run(acme) {
            publisher.publishDeliveryUpdate(task, "a line of the log")
            publisher.publishChatUpdate(chat, "a line of the reply")
            publisher.publishRepoInitProgress("core: cloning")
        }

        val destinations = ArgumentCaptor.forClass(String::class.java)
        verify(template, times(3)).convertAndSend(destinations.capture(), ArgumentCaptor.forClass(Any::class.java).capture())
        val project = requireNotNull(acme.projectId)
        assertEquals(
            listOf(ProjectTopics.taskLog(project, task), ProjectTopics.chat(project, chat), ProjectTopics.repoInit(project)),
            destinations.allValues,
        )
    }

    /**
     * Work that runs as no project publishes under the id no project has: a topic nobody can subscribe to, rather than
     * another project's.
     */
    @Test
    fun `with no project set, every event goes to no project's topic`() {
        val publisher = WebSocketEventPublisher(template, Tenancy(liveTenants = { emptyList() }, projectTenant = { null }))
        val task = UUID.randomUUID().toString()
        val chat = UUID.randomUUID().toString()

        TenantContext.run(null) {
            publisher.publishDeliveryUpdate(task, "a line of the log")
            publisher.publishChatUpdate(chat, "a line of the reply")
            publisher.publishRepoInitProgress("core: cloning")
        }

        val destinations = ArgumentCaptor.forClass(String::class.java)
        verify(template, times(3)).convertAndSend(destinations.capture(), ArgumentCaptor.forClass(Any::class.java).capture())
        assertEquals(
            listOf(
                ProjectTopics.taskLog(Tenant.NO_PROJECT, task),
                ProjectTopics.chat(Tenant.NO_PROJECT, chat),
                ProjectTopics.repoInit(Tenant.NO_PROJECT),
            ),
            destinations.allValues,
        )
    }

    /**
     * An event nobody gave a tenant is a path to wrap: reported once per kind of topic and calling chain, naming the
     * chain. One with a tenant, or one sent as nobody, is not reported.
     */
    @Test
    fun `an event published with no tenant is reported once per topic kind and chain, naming who published it`() {
        val reports = mutableListOf<String>()
        val publisher = WebSocketEventPublisher(template, TestTenancy.single(), reports::add)
        val acme = Tenant(UUID.randomUUID(), UUID.randomUUID(), "acme-web")

        repeat(2) { publisher.publishDeliveryUpdate("task", "a line of the log") }
        publisher.publishRepoInitProgress("core: cloning")
        TenantContext.run(acme) { publisher.publishDeliveryUpdate("task", "a line of the log") }
        TenantContext.runAsNobody { publisher.publishChatUpdate("chat", "a line of the reply") }

        assertEquals(2, reports.size, reports.toString())
        assertTrue(reports[0].startsWith("No tenant set for a WebSocket event on a task's log, from WebSocketEventPublisherTest."), reports[0])
        assertTrue(reports[1].startsWith("No tenant set for a WebSocket event on repository initialization, from "), reports[1])
    }
}
