package com.synder.cruise.delivery.prompts

import com.synder.cruise.delivery.domain.DeliveryPhase

/**
 * The prompts a project or an organization may write its own text for (v1): the five phases' instructions, and the project's
 * own build and test rules every session that changes code reads. Everything else a session reads — the guidelines block,
 * the scope rule, the no-tests rule, the review-comment rules, the blocks for several repositories, a continued run, a phase's
 * skills, the Jira input and the conflicts — stays the portal's, after the template.
 *
 * [margin] is how far the phase's text was indented in the code it came from: with the Jira excerpt in the prompt, the
 * prompt's own lines have always kept that indentation ([PromptTemplateRenderer]).
 */
enum class PromptKey(
    val title: String,
    val description: String,
    val phase: DeliveryPhase?,
    val margin: Int,
    val placeholders: List<PromptPlaceholder>,
) {
    RESEARCH(
        title = "Research",
        description = "What a Research session is told to do: describe the code as it is, and write research.md.",
        phase = DeliveryPhase.RESEARCH,
        margin = PHASE_MARGIN,
        placeholders = COMMON + listOf(Placeholders.CONTEXT, Placeholders.COMMIT_RULE, Placeholders.DOCUMENT, Placeholders.DOCUMENT_FILING),
    ),
    DESIGN(
        title = "Design",
        description = "What a Design session is told to do: the solution, its architecture and trade-offs, in design.md.",
        phase = DeliveryPhase.DESIGN,
        margin = PHASE_MARGIN,
        placeholders =
            COMMON +
                listOf(
                    Placeholders.CONTEXT,
                    Placeholders.PRIOR_DOCUMENTS,
                    Placeholders.DOCUMENT,
                    Placeholders.COMMIT_RULE,
                    Placeholders.DOCUMENT_FILING,
                ),
    ),
    PLAN(
        title = "Plan",
        description = "What a Plan session is told to do: the implementation plan, its tests and the PR size guardrails, in plan.md.",
        phase = DeliveryPhase.PLAN,
        margin = PHASE_MARGIN,
        placeholders =
            COMMON +
                listOf(
                    Placeholders.CONTEXT,
                    Placeholders.PRIOR_DOCUMENTS,
                    Placeholders.PR_MAX_FILES_BACKEND,
                    Placeholders.PR_MAX_LINES_BACKEND,
                    Placeholders.PR_MAX_FILES_FRONTEND,
                    Placeholders.DOCUMENT,
                    Placeholders.COMMIT_RULE,
                    Placeholders.DOCUMENT_FILING,
                ),
    ),
    IMPLEMENT(
        title = "Implement",
        description =
            "What an Implement session is told to do: the change, implement.md and the pull request. The PR title rule, the " +
                "no-reviewers rule and the two outcomes a session must end with follow the template and are the portal's.",
        phase = DeliveryPhase.IMPLEMENT,
        margin = IMPLEMENT_MARGIN,
        placeholders =
            COMMON +
                listOf(
                    Placeholders.CONTEXT,
                    Placeholders.PRIOR_DOCUMENTS,
                    Placeholders.TDD_RULE,
                    Placeholders.COMMIT_RULE,
                    Placeholders.STEPS,
                    Placeholders.IMPLEMENT_DOCUMENT,
                    Placeholders.PULL_REQUEST,
                ),
    ),
    REVIEW(
        title = "Review",
        description = "What the Review session is told to do: answer the pull request's comments and report where it stands.",
        phase = DeliveryPhase.REVIEW,
        margin = PHASE_MARGIN,
        placeholders =
            COMMON +
                listOf(Placeholders.VERIFY, Placeholders.APPROVAL_THRESHOLD, Placeholders.COMMIT_RULE, Placeholders.MERGE_CONDITION),
    ),
    PROJECT_RULES(
        title = "Project rules",
        description =
            "The project's own build and test rules, read by every session that changes code — the phases, bug fixes, CI " +
                "repairs, merges and review rounds — after the repository's guidelines and before the portal's scope rule.",
        phase = null,
        margin = 0,
        placeholders = emptyList(),
    ),
    ;

    fun placeholder(name: String): PromptPlaceholder? = placeholders.firstOrNull { it.name == name }

    companion object {
        /** The key whose template a phase's session reads; null for a phase that runs none (QA, DONE). */
        fun of(phase: DeliveryPhase): PromptKey? = entries.firstOrNull { it.phase == phase }
    }
}

/** The phase prompts' indentation in the code they came from: eight spaces, twelve for Implement's. */
private const val PHASE_MARGIN = 8

private const val IMPLEMENT_MARGIN = 12

/** The placeholders every phase template may use. */
private val COMMON = listOf(Placeholders.ISSUE_KEY, Placeholders.SUMMARY, Placeholders.BRANCH, Placeholders.REPO)
