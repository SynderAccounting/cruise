package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.settings.service.SettingValidator
import org.springframework.stereotype.Component

/** The check [DeliverySettingKeys.QA_TEST_SERVER_URL] passes when it is saved ([TestServerUrl.problem]). */
@Component
class TestServerUrlSetting : SettingValidator {
    override fun validate(
        key: String,
        value: String,
    ): String {
        if (key != DeliverySettingKeys.QA_TEST_SERVER_URL) return value
        TestServerUrl.problem(value)?.let { throw IllegalArgumentException("${DeliverySettingKeys.QA_TEST_SERVER_URL} $it") }
        return value.trim()
    }
}
