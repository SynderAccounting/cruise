package com.synder.cruise.configuration

import com.synder.cruise.tenancy.OncePerCaller
import com.synder.cruise.tenancy.Tenancy
import com.synder.cruise.tenancy.TenantContext
import java.util.UUID
import mu.KotlinLogging
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.messaging.simp.SimpMessagingTemplate
import org.springframework.stereotype.Component

private val logger = KotlinLogging.logger {}

/**
 * What the server streams to the browser. Each event goes to its topic under the project the current thread works for
 * ([Tenancy.currentProjectId]) — the project of the task or chat it is about, as every way work starts sets it.
 *
 * An event published with no tenant set goes, silently, to no project's topic. It is a path that needs a tenant, so it is
 * reported once per calling chain ([OncePerCaller]), like a statement or a setting read with no tenant. Work that runs as nobody has no tenant by choice
 * and is not reported.
 */
@Component
class WebSocketEventPublisher(
    private val messagingTemplate: SimpMessagingTemplate,
    private val tenancy: Tenancy,
    warn: (String) -> Unit,
) {
    /** The one Spring uses: reports go to the log. A test hands the primary constructor a function to collect them. */
    @Autowired
    constructor(
        messagingTemplate: SimpMessagingTemplate,
        tenancy: Tenancy,
    ) : this(messagingTemplate, tenancy, { message -> logger.warn { message } })

    private val reports = OncePerCaller(warn, machinery = setOf(WebSocketEventPublisher::class.java.name))

    fun publishDeliveryUpdate(
        taskId: String,
        payload: Any,
    ) {
        messagingTemplate.convertAndSend(ProjectTopics.taskLog(project("a task's log"), taskId), payload)
    }

    fun publishChatUpdate(
        chatId: String,
        payload: Any,
    ) {
        messagingTemplate.convertAndSend(ProjectTopics.chat(project("a chat"), chatId), payload)
    }

    fun publishRepoInitProgress(payload: Any) {
        messagingTemplate.convertAndSend(ProjectTopics.repoInit(project("repository initialization")), payload)
    }

    /** The project an event on a topic of [kind] goes under; reported when nobody set a tenant on the thread. */
    private fun project(kind: String): UUID {
        if (TenantContext.get() == null && !TenantContext.isNobody()) {
            reports.report("$NO_TENANT $kind") { chain -> "No tenant set for a WebSocket event on $kind, from $chain" }
        }
        return tenancy.currentProjectId()
    }

    private companion object {
        const val NO_TENANT = "a WebSocket event with no tenant on"
    }
}
