package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.config.PrimaryRepo
import com.synder.cruise.delivery.needshuman.service.ReviewRoundLimit

/** The settings every card of a list reads, read once for the list ([TaskCardReads]) rather than once a card. */
class CardSettings(
    /** Accounts whose approval is not a human one ([DeliverySettingsResolver.botLogins]). */
    val bots: Set<String>,
    /** The project's Jira status of each lifecycle step, `delivery.jira-status-map`. */
    val jiraStatusMap: Map<String, String>,
    /** The Jira label that marks an issue tested by its developer; empty when the project names none. */
    val devTestingLabel: String,
    /** The project's primary repository ([PrimaryRepo]); empty while it is not set. */
    val primaryRepo: String,
    /** How a test server's address is made from its label ([TestServerUrl]); empty or null when there is none. */
    val testServerPattern: String?,
    /** After how many minutes without a heartbeat a QA agent at work shows as silent ([QaAgentWorkingInfo.silentAfter]). */
    val qaSilenceMinutes: Int = DEFAULT_QA_SILENCE_MINUTES,
    /** How many review rounds a pull request may have before Cruise stops for a person ([ReviewRoundLimit]). */
    val reviewRoundsMax: Int = ReviewRoundLimit.DEFAULT_MAX,
) {
    companion object {
        fun of(settings: DeliverySettingsResolver): CardSettings {
            // Typed nullable on purpose: a mocked resolver answers null for a read nobody stubbed.
            val label: String? = settings.getString(DeliverySettingKeys.QA_DEV_TESTING_LABEL, "")
            val testServer: String? = settings.getString(DeliverySettingKeys.QA_TEST_SERVER_URL, "")
            // As the two above: an unstubbed read of a mocked resolver answers null.
            val silence: Int? = settings.getInt(DeliverySettingKeys.QA_AGENT_SILENCE_MINUTES, DEFAULT_QA_SILENCE_MINUTES)
            val rounds: Int? = settings.getInt(DeliverySettingKeys.REVIEW_ROUNDS_MAX, ReviewRoundLimit.DEFAULT_MAX)
            return CardSettings(
                bots = settings.botLogins(),
                jiraStatusMap = settings.getStringMap(DeliverySettingKeys.JIRA_STATUS_MAP, emptyMap()),
                devTestingLabel = label.orEmpty(),
                primaryRepo = PrimaryRepo.orderOf(settings),
                testServerPattern = testServer,
                qaSilenceMinutes = (silence ?: DEFAULT_QA_SILENCE_MINUTES).coerceAtLeast(1),
                reviewRoundsMax = (rounds ?: ReviewRoundLimit.DEFAULT_MAX).coerceAtLeast(1),
            )
        }

        /** `delivery.qa-agent-silence-minutes` when no setting names it. */
        const val DEFAULT_QA_SILENCE_MINUTES = 30
    }
}
