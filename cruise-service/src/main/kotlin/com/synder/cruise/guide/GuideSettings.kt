package com.synder.cruise.guide

import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.settings.domain.PlatformSettingKeys
import org.springframework.stereotype.Component

/** What the Delivery page's guide takes from the platform's settings, read through [DeliverySettingsResolver]. */
@Component
class GuideSettings(
    private val settings: DeliverySettingsResolver,
) {
    /** The Markdown that tells a person how to install the command line; null while none is set. */
    fun cliInstall(): String? = settings.getString(PlatformSettingKeys.CLI_INSTALL, "").trim().ifEmpty { null }
}
