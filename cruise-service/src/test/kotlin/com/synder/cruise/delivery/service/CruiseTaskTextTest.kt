package com.synder.cruise.delivery.service

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** How a task made in Cruise is named and keyed where a Jira issue would be. */
class CruiseTaskTextTest {
    @Test
    fun `a prefix is made from the project's key - initials of several words, else four letters, never the Jira key`() {
        assertThat(TaskKeys.derived("backend")).isEqualTo("BACK")
        assertThat(TaskKeys.derived("web")).isEqualTo("WEB")
        assertThat(TaskKeys.derived("qa-automation")).isEqualTo("QA")
        assertThat(TaskKeys.derived("b-importer")).isEqualTo("BI")
        assertThat(TaskKeys.derived("x")).isEqualTo("TASK")
        assertThat(TaskKeys.derived("set", jiraKey = "SET")).isEqualTo("SETC")
        assertThat(TaskKeys.derived("a2-b3-c4")).isEqualTo("ABC")
    }

    @Test
    fun `a prompt names a task made in Cruise as one, and leaves the rest as it is`() {
        val prompt = "You are a Cruise Developer performing the PLAN phase for Jira issue WEB-1: \"x\".\nJIRA ISSUE: WEB-1\nRest."

        assertThat(PhasePromptBuilder.forCruiseTask(prompt))
            .isEqualTo(
                "You are a Cruise Developer performing the PLAN phase for Cruise task WEB-1: \"x\".\nCRUISE TASK (no Jira issue): WEB-1\nRest.",
            )
    }
}
