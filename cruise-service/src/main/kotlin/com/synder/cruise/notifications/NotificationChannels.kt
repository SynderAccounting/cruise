package com.synder.cruise.notifications

import org.springframework.stereotype.Component

/** Every channel there is, by id. */
@Component
class NotificationChannels(
    channels: List<NotificationChannel>,
) {
    val all: List<NotificationChannel> = channels.sortedBy { ORDER.indexOf(it.id).let { at -> if (at < 0) ORDER.size else at } }

    fun byId(id: String): NotificationChannel? = all.firstOrNull { it.id == id }

    private companion object {
        val ORDER = listOf(ChannelIds.JIRA, ChannelIds.SLACK, ChannelIds.GITHUB)
    }
}
