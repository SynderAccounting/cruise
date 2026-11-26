package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

/** Where Slack and Chat put a new task (ACME-1459): Cruise unless the project says Jira and has one. */
class NewTaskTargetTest {
    private val settings: DeliverySettingsResolver = mock(DeliverySettingsResolver::class.java)
    private val target = NewTaskTarget(settings)

    private fun configured(
        value: String,
        jiraProject: String,
    ) {
        `when`(settings.getString(DeliverySettingKeys.NEW_TASK_TARGET, NewTaskTarget.CRUISE)).thenReturn(value)
        `when`(settings.getString(DeliverySettingKeys.JIRA_PROJECT_KEY, "")).thenReturn(jiraProject)
    }

    @Test
    fun `a new task goes to Jira only when the project says so and has a Jira project`() {
        configured("JIRA_AND_CRUISE", "ACME")
        assertThat(target.inJira()).isTrue()

        configured("jira_and_cruise", "")
        assertThat(target.inJira()).describedAs("no Jira project").isFalse()

        configured("CRUISE", "ACME")
        assertThat(target.inJira()).isFalse()

        configured("anything else", "ACME")
        assertThat(target.inJira()).isFalse()
    }

    @Test
    fun `the setting takes CRUISE or JIRA_AND_CRUISE, in capitals, and passes every other key`() {
        assertThat(target.validate(DeliverySettingKeys.NEW_TASK_TARGET, " jira_and_cruise ")).isEqualTo("JIRA_AND_CRUISE")
        assertThat(target.validate(DeliverySettingKeys.NEW_TASK_TARGET, "")).isEqualTo("")
        assertThatThrownBy { target.validate(DeliverySettingKeys.NEW_TASK_TARGET, "JIRA") }.isInstanceOf(IllegalArgumentException::class.java)
        assertThat(target.validate("delivery.other", "JIRA")).isEqualTo("JIRA")
    }
}
