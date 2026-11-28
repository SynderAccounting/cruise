package com.synder.cruise.delivery.prompts

/** Every placeholder, by name: one description each, whichever template holds it. */
object Placeholders {
    val ISSUE_KEY = PromptPlaceholder("ISSUE_KEY", required = false, description = "The Jira issue key, e.g. ACME-38.")
    val SUMMARY = PromptPlaceholder("SUMMARY", required = false, description = "The issue's summary (its title).")
    val BRANCH = PromptPlaceholder("BRANCH", required = false, description = "The task's branch in this repository.")
    val REPO = PromptPlaceholder("REPO", required = false, description = "The repository this session works in.")

    val CONTEXT =
        PromptPlaceholder(
            "CONTEXT",
            required = true,
            description =
                "What the portal read about the issue: the Jira excerpt (description, acceptance criteria, mapped fields, " +
                    "comments, attachments, what could not be read) and the snapshot of the task's sources. Empty when there is neither.",
        )
    val PRIOR_DOCUMENTS =
        PromptPlaceholder(
            "PRIOR_DOCUMENTS",
            required = true,
            description = "The line naming the earlier phases' documents to read first (docs/<KEY>/research.md, …); empty on a first phase.",
        )
    val DOCUMENT =
        PromptPlaceholder(
            "DOCUMENT",
            required = true,
            description = "Where the phase's document goes (docs/<KEY>/<phase>.md) and the sections it must have — the portal reads it back.",
            mode = PlaceholderMode.BLOCK,
        )
    val DOCUMENT_FILING =
        PromptPlaceholder(
            "DOCUMENT_FILING",
            required = true,
            description =
                "What to do with the document once written: commit it locally (never push), or leave it for the portal to file " +
                    "— as Settings → Files says.",
            mode = PlaceholderMode.BLOCK,
        )
    val COMMIT_RULE =
        PromptPlaceholder(
            "COMMIT_RULE",
            required = true,
            description = "The rule line against AI attribution, sign-off and trailer lines in commits.",
            mode = PlaceholderMode.BLOCK,
        )
    val PR_MAX_FILES_BACKEND = PromptPlaceholder("PR_MAX_FILES_BACKEND", required = false, description = "PR size guardrail: most backend files.")
    val PR_MAX_LINES_BACKEND = PromptPlaceholder("PR_MAX_LINES_BACKEND", required = false, description = "PR size guardrail: most backend lines.")
    val PR_MAX_FILES_FRONTEND = PromptPlaceholder("PR_MAX_FILES_FRONTEND", required = false, description = "PR size guardrail: most frontend files.")
    val TDD_RULE =
        PromptPlaceholder(
            "TDD_RULE",
            required = true,
            description =
                "A new line with the TDD rule when Settings require TDD and tests run in sessions; nothing otherwise. Put it " +
                    "right after a heading: it starts its own line.",
            mode = PlaceholderMode.LATE,
        )
    val STEPS =
        PromptPlaceholder(
            "STEPS",
            required = true,
            description =
                "The STEPS and RETRY LOOP sections: red-green with tests, or build-and-lint when tests are left to CI — ending " +
                    "with the commit.",
            mode = PlaceholderMode.LATE,
        )
    val IMPLEMENT_DOCUMENT =
        PromptPlaceholder(
            "DOCUMENT",
            required = true,
            description = "Step 1: create docs/<KEY>/implement.md with its sections — the portal reads it back.",
            mode = PlaceholderMode.BLOCK,
        )
    val PULL_REQUEST =
        PromptPlaceholder(
            "PULL_REQUEST",
            required = true,
            description = "Steps 2-4: push the branch, open the pull request with gh pr create, print its URL on a line of its own.",
            mode = PlaceholderMode.BLOCK,
        )
    val VERIFY =
        PromptPlaceholder(
            "VERIFY",
            required = false,
            description = "How a fix is verified: \"run tests\", or \"run the build and the linter\" when tests are left to CI.",
        )
    val APPROVAL_THRESHOLD =
        PromptPlaceholder("APPROVAL_THRESHOLD", required = false, description = "How many approvals a pull request needs (Settings).")
    val MERGE_CONDITION =
        PromptPlaceholder(
            "MERGE_CONDITION",
            required = true,
            description = "When to report \"Ready to merge\": the approvals needed, at least one of them a person's — the portal's own rule.",
            mode = PlaceholderMode.BLOCK,
        )
}
