package com.synder.cruise.delivery.prompts

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class PromptTemplateRendererTest {
    private fun builtin(key: PromptKey) = PromptTemplateCatalog.builtin(key)

    @Test
    fun `every built-in template is valid`() {
        for (key in PromptKey.entries) {
            assertThat(PromptTemplateRenderer.problems(key, builtin(key))).describedAs("$key built-in").isEmpty()
        }
    }

    @Test
    fun `an empty text is refused`() {
        assertThat(PromptTemplateRenderer.problems(PromptKey.RESEARCH, "  \n ")).containsExactly("The prompt is empty.")
        assertThat(PromptTemplateRenderer.problems(PromptKey.PROJECT_RULES, "")).containsExactly("The prompt is empty.")
    }

    @Test
    fun `a text over 40 000 characters is refused`() {
        val long = builtin(PromptKey.RESEARCH) + "\n" + "x".repeat(PromptTemplateRenderer.MAX_LENGTH)

        assertThat(PromptTemplateRenderer.problems(PromptKey.RESEARCH, long)).singleElement().asString().contains("at most 40000")
    }

    @Test
    fun `a REQUIRED placeholder missing or written twice is refused, with what it is for`() {
        val missing = builtin(PromptKey.RESEARCH).replace("{{DOCUMENT_FILING}}", "")
        val twice = builtin(PromptKey.RESEARCH) + "\n{{CONTEXT}}"

        assertThat(PromptTemplateRenderer.problems(PromptKey.RESEARCH, missing))
            .singleElement()
            .asString()
            .startsWith("{{DOCUMENT_FILING}} is missing — it is required:")
            .contains("Settings → Files")
        assertThat(PromptTemplateRenderer.problems(PromptKey.RESEARCH, twice))
            .containsExactly("{{CONTEXT}} appears 2 times — it must appear exactly once.")
    }

    @Test
    fun `an OPTIONAL placeholder may appear any number of times, or not at all`() {
        val body = builtin(PromptKey.RESEARCH).replace("{{REPO}}", "the repository").plus("\nAgain: {{ISSUE_KEY}}, {{ISSUE_KEY}}.")

        assertThat(PromptTemplateRenderer.problems(PromptKey.RESEARCH, body)).isEmpty()
    }

    @Test
    fun `an unknown placeholder, or one not written exactly, is refused`() {
        val body = builtin(PromptKey.DESIGN) + "\n{{TICKET}} {{ issue_key }} {{issue_key}} {{STEPS}}"

        val problems = PromptTemplateRenderer.problems(PromptKey.DESIGN, body)

        assertThat(problems).hasSize(4)
        assertThat(problems.map { it.substringBefore(" — ") })
            .containsExactly(
                "Unknown placeholder {{TICKET}}",
                "Unknown placeholder {{ issue_key }}",
                "Unknown placeholder {{issue_key}}",
                "Unknown placeholder {{STEPS}}",
            )
        // The project rules take no placeholder at all.
        assertThat(PromptTemplateRenderer.problems(PromptKey.PROJECT_RULES, "Run {{REPO}}'s linter."))
            .singleElement()
            .asString()
            .contains("placeholders are none")
    }

    /** Only a name between double braces is a placeholder: a workflow's, a chart's or JSX's syntax is text, kept as written. */
    @Test
    fun `braces around anything but a name are text, allowed and untouched`() {
        val literal =
            "Use \${{ secrets.GH_TOKEN }} in the workflow and {{ .Values.image }} in the chart.\n" +
                "JSX: style={{ color: 'red' }}, {single}, {{a.b}}, {{-}} and {{ }}."

        assertThat(PromptTemplateRenderer.problems(PromptKey.PROJECT_RULES, literal)).isEmpty()
        assertThat(PromptTemplateRenderer.render(PromptKey.PROJECT_RULES, literal, emptyMap())).isEqualTo(literal)
        val research = builtin(PromptKey.RESEARCH) + "\n" + literal
        assertThat(PromptTemplateRenderer.problems(PromptKey.RESEARCH, research)).isEmpty()
        assertThat(PromptTemplateRenderer.render(PromptKey.RESEARCH, research, mapOf("ISSUE_KEY" to "ACME-1"))).endsWith(literal)
    }

    @Test
    fun `a name between braces that no placeholder has is refused, whatever its case or spacing`() {
        assertThat(PromptTemplateRenderer.problems(PromptKey.PROJECT_RULES, "{{ issue_key }} {{Issue_Key}} {{_x}}").map { it.substringBefore(" — ") })
            .containsExactly("Unknown placeholder {{ issue_key }}", "Unknown placeholder {{Issue_Key}}", "Unknown placeholder {{_x}}")
    }

    /** The project rules are no raw string of the code's: a person's indentation is theirs, even when every line has it. */
    @Test
    fun `the project rules keep their own indentation`() {
        val rules = "  - Run the linter.\n    - and the type-check.\n\n  - Never the e2e suite."

        assertThat(PromptTemplateRenderer.render(PromptKey.PROJECT_RULES, rules, emptyMap())).isEqualTo(rules)
    }

    @Test
    fun `a value is never searched for placeholders itself`() {
        val rendered =
            PromptTemplateRenderer.render(
                PromptKey.REVIEW,
                "Review {{ISSUE_KEY}}: {{SUMMARY}}\n{{COMMIT_RULE}}\n{{MERGE_CONDITION}}",
                mapOf("ISSUE_KEY" to "{{SUMMARY}}", "SUMMARY" to "s", "COMMIT_RULE" to "- rule", "MERGE_CONDITION" to "MERGE"),
            )

        assertThat(rendered).isEqualTo("Review {{SUMMARY}}: s\n- rule\nMERGE")
    }

    @Test
    fun `a person's template renders flush left, a block value's later lines with it`() {
        val rendered =
            PromptTemplateRenderer.render(
                PromptKey.PLAN,
                "Plan {{ISSUE_KEY}} carefully.\n  Indented note.\n\n{{DOCUMENT}}\nLimit: {{PR_MAX_FILES_BACKEND}} files.",
                mapOf("ISSUE_KEY" to "ACME-1", "DOCUMENT" to "Create plan.md:\n# One\n# Two", "PR_MAX_FILES_BACKEND" to "20"),
            )

        assertThat(rendered).isEqualTo("Plan ACME-1 carefully.\n  Indented note.\n\nCreate plan.md:\n# One\n# Two\nLimit: 20 files.")
    }

    /**
     * The layout every phase prompt with a Jira excerpt has had: the excerpt's column-0 lines leave trimIndent nothing to
     * trim, so the template's own lines keep the margin they had in the code. Reproduced, not fixed: the goldens hold it.
     */
    @Test
    fun `a multi-line context leaves the template's lines at the key's margin`() {
        val rendered =
            PromptTemplateRenderer.render(
                PromptKey.RESEARCH,
                "Research {{ISSUE_KEY}}.\n\n{{CONTEXT}}\n\n{{DOCUMENT}}",
                mapOf("ISSUE_KEY" to "ACME-1", "CONTEXT" to "JIRA ISSUE: ACME-1\nSummary: s", "DOCUMENT" to "Create:\n# One"),
            )

        assertThat(rendered).isEqualTo("        Research ACME-1.\n\n        JIRA ISSUE: ACME-1\nSummary: s\n\n        Create:\n        # One")
    }

    @Test
    fun `a late value goes in after the margin is settled`() {
        val rendered =
            PromptTemplateRenderer.render(
                PromptKey.IMPLEMENT,
                "RULES:{{TDD_RULE}}\n{{STEPS}}",
                mapOf("TDD_RULE" to "\n- TDD", "STEPS" to "STEPS:\n1. one\n  2. two"),
            )

        assertThat(rendered).isEqualTo("RULES:\n- TDD\nSTEPS:\n1. one\n  2. two")
    }

    @Test
    fun `a kept text has plain line ends and no blank lines around it`() {
        assertThat(PromptTemplateRenderer.normalize("\r\n\n  \nfirst\r\n  second  \r\n\n\n")).isEqualTo("first\n  second")
    }
}
