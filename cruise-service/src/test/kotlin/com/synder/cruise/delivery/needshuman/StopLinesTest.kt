package com.synder.cruise.delivery.needshuman

import com.synder.cruise.delivery.needshuman.service.StopLines
import com.synder.cruise.delivery.needshuman.service.StopLines.Kind
import com.synder.cruise.delivery.needshuman.service.StopLines.Line
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** The lines an agent stops its task with: at the start of a line, upper case, saying something. */
class StopLinesTest {
    @Test
    fun `a stop line is read at the start of a line, after a list mark, a quote or emphasis`() {
        val text =
            """
            ## Summary
            Done the refund memo.
            NEEDS HUMAN: the sandbox needs a 2FA code only Kate has
            - PLAN CONFLICT: added an HTTP client the plan did not ask for
            > **NEEDS HUMAN:** product must choose the memo's wording
            """.trimIndent()

        assertThat(StopLines.parse(text)).containsExactly(
            Line(Kind.NEEDS_HUMAN, "the sandbox needs a 2FA code only Kate has"),
            Line(Kind.PLAN_CONFLICT, "added an HTTP client the plan did not ask for"),
            Line(Kind.NEEDS_HUMAN, "product must choose the memo's wording"),
        )
    }

    @Test
    fun `prose, a placeholder, a none and a repeated line stop nothing more`() {
        val text =
            """
            The task needs human review as usual: NEEDS HUMAN: in the middle of a line is prose.
            Needs human: lower case is prose too
            NEEDS HUMAN: <what you need from a person, and why>
            NEEDS HUMAN: none
            PLAN CONFLICT:
            NEEDS HUMAN: access to the billing database
            NEEDS HUMAN: access to the billing database
            """.trimIndent()

        assertThat(StopLines.parse(text)).containsExactly(Line(Kind.NEEDS_HUMAN, "access to the billing database"))
    }
}
