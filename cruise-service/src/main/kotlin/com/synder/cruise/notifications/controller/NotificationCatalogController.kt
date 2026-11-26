package com.synder.cruise.notifications.controller

import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.notifications.BuiltInMessages
import com.synder.cruise.notifications.EventType
import com.synder.cruise.notifications.MentionRole
import com.synder.cruise.notifications.NotificationChannels
import com.synder.cruise.notifications.TaskFields
import com.synder.cruise.notifications.dto.BuiltInMessageView
import com.synder.cruise.notifications.dto.ChannelOptionView
import com.synder.cruise.notifications.dto.DestinationView
import com.synder.cruise.notifications.dto.LabelledValue
import com.synder.cruise.notifications.dto.NotificationCatalog
import com.synder.cruise.notifications.dto.NotificationChannelView
import com.synder.cruise.notifications.dto.NotificationEventView
import com.synder.cruise.notifications.phaseTitle
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/**
 * What the Notifications page builds its lists from: the events of the catalog, the channels of the registry — a channel added
 * to Cruise shows up here and nowhere needs a change — the mention roles, and the built-in messages a reset goes back to.
 */
@RestController
@RequestMapping("/api/notifications")
class NotificationCatalogController(
    private val channels: NotificationChannels,
) {
    @GetMapping("/catalog")
    fun catalog(): ResponseEntity<NotificationCatalog> =
        ResponseEntity.ok(
            NotificationCatalog(
                events =
                    EventType.entries.map {
                        NotificationEventView(
                            id = it.id,
                            title = it.title,
                            description = it.description,
                            group = it.group.name,
                            groupTitle = it.group.title,
                            fields = it.fields,
                            subject = it.subject.name,
                            question = it.question?.name,
                            byPhase = it.byPhase,
                        )
                    },
                channels =
                    channels.all.map { channel ->
                        val availability = channel.availability()
                        NotificationChannelView(
                            id = channel.id,
                            title = channel.title,
                            description = channel.description,
                            connected = availability.connected,
                            why = availability.why,
                            roles = channel.roles.map { it.name },
                            options = channel.options.map { o -> ChannelOptionView(o.name, o.label, o.values.map { (v, l) -> LabelledValue(v, l) }) },
                            connectionSection = channel.connectionSection,
                        )
                    },
                roles = MentionRole.entries.map { LabelledValue(it.name, it.label) },
                builtIns =
                    BuiltInMessages.ALL.map { message ->
                        BuiltInMessageView(
                            id = message.id,
                            event = message.event.id,
                            text = message.text,
                            to = message.to.mapValues { (_, d) -> DestinationView(d.mention.map { it.name }, d.via?.name) },
                            fixed = message.fixed.toList(),
                        )
                    },
                phases = DeliveryPhase.entries.filter { it != DeliveryPhase.DONE }.map { LabelledValue(it.name, phaseTitle(it)) },
                taskFields = TaskFields.ALL,
            ),
        )
}
