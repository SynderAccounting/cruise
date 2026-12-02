package com.synder.cruise.delivery.domain

import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.entry
import org.junit.jupiter.api.Test

/** A task's skills turned off, `PHASE:skill id` entries: read by phase in phase order, and one phase's replaced whole. */
class SkippedSkillsTest {
    private val a = UUID.randomUUID()
    private val b = UUID.randomUUID()
    private val c = UUID.randomUUID()

    @Test
    fun `entries are read by phase in phase order, and one that names no phase or no id is left out`() {
        val csv = "PLAN:$b, RESEARCH:$a,PLAN:$c,NOPE:$a,PLAN:not-an-id,PLAN:$b,,IMPLEMENT"

        assertThat(SkippedSkills.of(csv)).containsExactly(entry(DeliveryPhase.RESEARCH, listOf(a)), entry(DeliveryPhase.PLAN, listOf(b, c)))
        assertThat(SkippedSkills.inPhase(csv, DeliveryPhase.PLAN)).containsExactlyInAnyOrder(b, c)
        assertThat(SkippedSkills.inPhase(csv, DeliveryPhase.DESIGN)).isEmpty()
        assertThat(SkippedSkills.of("")).isEmpty()
    }

    @Test
    fun `a phase's skills are replaced whole, the other phases' kept, and none gives the phase back to the project's choice`() {
        val csv = SkippedSkills.with("", DeliveryPhase.PLAN, listOf(b, a, b))

        assertThat(csv).isEqualTo("PLAN:$b,PLAN:$a")
        val both = SkippedSkills.with(csv, DeliveryPhase.RESEARCH, listOf(c))
        assertThat(both).isEqualTo("RESEARCH:$c,PLAN:$b,PLAN:$a")
        assertThat(SkippedSkills.with(both, DeliveryPhase.PLAN, emptyList())).isEqualTo("RESEARCH:$c")
    }
}
