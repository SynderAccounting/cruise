package com.synder.cruise.notifications

import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.configuration.PortalLinks
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.repository.TaskLinkRepository
import com.synder.cruise.delivery.service.TaskGitHubIdentityService
import com.synder.cruise.delivery.service.TaskJiraStatusService
import com.synder.cruise.delivery.service.TaskLog
import com.synder.cruise.delivery.service.noPersonalTokens
import com.synder.cruise.integration.CredentialResolver
import com.synder.cruise.integration.jira.JiraClient
import com.synder.cruise.notifications.channels.JiraNotificationChannel
import com.synder.cruise.notifications.channels.SlackNotificationChannel
import com.synder.cruise.notifications.service.NotifierService
import org.mockito.Mockito
import org.springframework.beans.factory.ObjectProvider

/** Connections that all answer something: every channel counts as connected. */
internal fun connectedCredentials(): CredentialResolver =
    Mockito.mock(CredentialResolver::class.java) { call -> if (call.method.name == "resolveOrNull") "set" else null }

/** A provider with no channels in it: the settings' check then asks no channel about its roles. */
@Suppress("UNCHECKED_CAST")
internal fun noChannels(): ObjectProvider<NotificationChannels> = Mockito.mock(ObjectProvider::class.java) as ObjectProvider<NotificationChannels>

/**
 * The real notifier over [jira], with the built-in messages (or what [settings] holds under `delivery.notifications`) and Jira
 * as its only channel — what a test of an emitter needs to see the comment it used to post itself.
 */
internal fun jiraNotifier(
    jira: JiraClient,
    settings: DeliverySettingsResolver,
    taskLog: TaskLog,
    links: TaskLinkRepository = Mockito.mock(TaskLinkRepository::class.java),
    identity: TaskGitHubIdentityService = noPersonalTokens(),
): NotifierService {
    // A mocked resolver answers null where the notifier reads its setting: the built-in messages are what it should read.
    if (Mockito.mockingDetails(settings).isMock) {
        Mockito.lenient().`when`(settings.getString(DeliverySettingKeys.NOTIFICATIONS, "")).thenReturn("")
    }
    val channel = JiraNotificationChannel(jira, links, TaskJiraStatusService(jira, settings, links), MentionPeople(identity), connectedCredentials())
    val slack = Mockito.mock(SlackNotificationChannel::class.java)
    Mockito.lenient().`when`(slack.availability()).thenReturn(ChannelAvailability(false, "Slack is not connected"))
    return NotifierService(
        NotificationSettings(settings, ObjectMapper(), noChannels()),
        NotificationChannels(listOf(channel)),
        slack,
        links,
        settings,
        Mockito.mock(PortalLinks::class.java),
        taskLog,
    )
}
