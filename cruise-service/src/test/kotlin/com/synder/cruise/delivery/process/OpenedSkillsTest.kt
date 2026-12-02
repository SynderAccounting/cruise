package com.synder.cruise.delivery.process

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** A run lets go of its skills once, and a failure to never fails the run's close ([AgentRun.close]). */
class OpenedSkillsTest {
    @Test
    fun `a release that fails is not thrown on, and a second close releases nothing`() {
        var releases = 0
        val opened =
            OpenedSkills(emptyList()) {
                releases++
                error("the settings could not be read")
            }

        opened.close()
        opened.close()

        assertThat(releases).isEqualTo(1)
    }
}
