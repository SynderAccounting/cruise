package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.prompts.PromptTemplates
import java.time.Instant
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PhasePromptBuilderBugFixTest {
    /** The bug-fix prompt is the only prompt that still names reviewers — the task phases stopped when the
     *  portal took over requesting them, and these three cases moved here with the block they cover.
     *  [repoReviewer] stands in for the per-repository map that replaced the old global backend list. */
    private fun bugFixPromptWith(
        repoReviewer: String,
        frontend: String,
    ): String =
        PhasePromptBuilder.buildBugFixPrompt(
            bugKey = "ACME-1235",
            bugSummary = "Export crashes on empty list",
            bugDescription = null,
            taskBranch = "ACME-1234-AI-export",
            repos = listOf("backend"),
            fixBranch = "ACME-1235-AI-export-crash",
            reviewersByRepo = if (repoReviewer.isEmpty()) emptyMap() else mapOf("backend" to listOf(repoReviewer)),
            reviewersFrontend = frontend,
            commitFixReport = true,
        )

    @Test
    fun `the reviewers step names the repository's own reviewer`() {
        val p = bugFixPromptWith(repoReviewer = "botX", frontend = "")

        assertTrue(p.contains("backend PRs: botX"), "expected the repository's configured reviewer but was:\n$p")
    }

    @Test
    fun `one side configured leaves no dangling label for the other`() {
        val p = bugFixPromptWith(repoReviewer = "botX", frontend = "")

        assertFalse(p.contains("Frontend"), "a frontend label with nobody behind it, in:\n$p")
        assertFalse(p.contains("Mixed PRs"), "'Mixed PRs' needs both sides configured, in:\n$p")
    }

    @Test
    fun `both sides configured are listed, and so is the mixed case`() {
        val p = bugFixPromptWith(repoReviewer = "botX", frontend = "botY")

        assertTrue(p.contains("backend PRs: botX"), "the repository's reviewer, in:\n$p")
        assertTrue(p.contains("botY"), "frontend reviewer, in:\n$p")
        assertTrue(p.contains("Mixed PRs: both"), "the mixed-PR line, in:\n$p")
    }

    /** Nothing configured anywhere stays a numbered step, not a dangling sentence. */
    @Test
    fun `no reviewers anywhere still reads as step four`() {
        val p = bugFixPromptWith(repoReviewer = "", frontend = "")

        assertTrue(
            p.contains("4. Add reviewers: assign per your team's convention (no default reviewers configured)."),
            "expected the fallback step, in:\n$p",
        )
    }

    @Test
    fun `bugfix prompt carries bug detail, task branch, repos, base branch and print-PR instruction`() {
        val p =
            PhasePromptBuilder.buildBugFixPrompt(
                bugKey = "ACME-1235",
                bugSummary = "Export crashes on empty list",
                bugDescription = "1. open export 2. empty list 3. crash",
                taskBranch = "ACME-1234-AI-export",
                repos = listOf("backend", "billing-api"),
                fixBranch = "ACME-1235-AI-export-crash",
                reviewersFrontend = "@b",
                commitFixReport = true,
            )

        assertTrue(p.contains("ACME-1235"), "bug key")
        assertTrue(p.contains("Export crashes on empty list"), "bug summary")
        assertTrue(p.contains("1. open export"), "steps / description")
        assertTrue(p.contains("ACME-1234-AI-export"), "task (base) branch")
        assertTrue(p.contains("ACME-1235-AI-export-crash"), "fix branch")
        assertTrue(p.contains("billing-api"), "repo list")
        assertTrue(p.lowercase().contains("which repo"), "instruction to decide which repos")
        assertTrue(p.lowercase().contains("print") && p.contains("pull"), "instruction to print PR URL(s)")
        assertTrue(p.lowercase().contains("push"), "must instruct to push the branch")
    }

    @Test
    fun `bugfix prompt handles a blank description`() {
        val p =
            PhasePromptBuilder.buildBugFixPrompt(
                bugKey = "ACME-9",
                bugSummary = "Typo",
                bugDescription = null,
                taskBranch = "ACME-1-AI-x",
                repos = listOf("backend"),
                fixBranch = "ACME-9-AI-typo",
                reviewersFrontend = "",
                commitFixReport = true,
            )
        assertTrue(p.contains("ACME-9"))
        assertTrue(p.contains("ACME-9-AI-typo"))
    }

    @Test
    fun `bugfix prompt carries the project's build rules`() {
        val p =
            PhasePromptBuilder.buildBugFixPrompt(
                bugKey = "ACME-9",
                bugSummary = "Typo",
                bugDescription = null,
                taskBranch = "ACME-1-AI-x",
                repos = listOf("backend"),
                fixBranch = "ACME-9-AI-typo",
                reviewersFrontend = "",
                templates = PromptTemplates.BUILT_IN,
                commitFixReport = true,
            )
        assertTrue(p.contains("PROJECT BUILD & TEST RULES (MANDATORY)"), "the project's build rules")
    }

    @Test
    fun `bugfix prompt includes recent jira comments with author and NEW marker`() {
        val comments =
            listOf(
                com.synder.cruise.integration.jira.JiraComment(
                    "Jane QA",
                    Instant.parse("2026-07-13T10:00:00Z"),
                    "first report",
                ),
                com.synder.cruise.integration.jira.JiraComment(
                    "Jane QA",
                    Instant.parse("2026-07-14T19:10:00Z"),
                    "still broken after the fix",
                ),
            )

        val p =
            PhasePromptBuilder.buildBugFixPrompt(
                bugKey = "ACME-2",
                bugSummary = "Broken link",
                bugDescription = "steps",
                taskBranch = "ACME-1-AI-x",
                repos = listOf("backend"),
                fixBranch = "ACME-2-AI-fix-r1",
                reviewersFrontend = "",
                jiraComments = comments,
                newCommentsSince = Instant.parse("2026-07-14T00:00:00Z"),
                commitFixReport = true,
            )

        assertTrue(p.contains("RECENT JIRA COMMENTS"), "comments section header")
        assertTrue(p.contains("Jane QA"), "comment author")
        assertTrue(p.contains("first report"), "older comment text")
        assertTrue(p.contains("still broken after the fix"), "newer comment text")
        val newIdx = p.indexOf("still broken after the fix")
        val markerIdx = p.indexOf("[NEW since last fix]")
        assertTrue(markerIdx in 0 until newIdx, "NEW marker must be on the post-merge comment line")
        assertTrue(!p.substring(0, p.indexOf("first report")).contains("[NEW since last fix]"), "older comment must not be marked NEW")
    }

    @Test
    fun `bugfix prompt keeps template lines flush-left when comments are present`() {
        val p =
            PhasePromptBuilder.buildBugFixPrompt(
                bugKey = "ACME-2",
                bugSummary = "Broken link",
                bugDescription = "steps",
                taskBranch = "ACME-1-AI-x",
                repos = listOf("backend"),
                fixBranch = "ACME-2-AI-fix",
                reviewersFrontend = "",
                jiraComments =
                    listOf(
                        com.synder.cruise.integration.jira
                            .JiraComment("QA", null, "a real comment"),
                    ),
                commitFixReport = true,
            )

        assertTrue(p.lines().any { it == "CONTEXT:" }, "template lines must not carry leading indentation")
        assertTrue(p.lines().any { it == "RULES:" })
    }

    @Test
    fun `bugfix prompt keeps the newest comments when the section budget overflows`() {
        val big = "y".repeat(1_900)
        val comments =
            (1..10).map { i ->
                com.synder.cruise.integration.jira.JiraComment(
                    "QA",
                    java.time.Instant.parse("2026-07-0${(i % 9) + 1}T10:00:00Z"),
                    "cmt-$i $big",
                )
            }

        val p =
            PhasePromptBuilder.buildBugFixPrompt(
                bugKey = "ACME-2",
                bugSummary = "Broken link",
                bugDescription = "steps",
                taskBranch = "ACME-1-AI-x",
                repos = listOf("backend"),
                fixBranch = "ACME-2-AI-fix",
                reviewersFrontend = "",
                jiraComments = comments,
                commitFixReport = true,
            )

        assertTrue(p.contains("cmt-10 "), "newest comment must survive the budget cut")
        assertTrue(!p.contains("cmt-1 "), "oldest comment is the one sacrificed")
    }

    @Test
    fun `bugfix prompt omits the comments section when there are none`() {
        val p =
            PhasePromptBuilder.buildBugFixPrompt(
                bugKey = "ACME-2",
                bugSummary = "Broken link",
                bugDescription = "steps",
                taskBranch = "ACME-1-AI-x",
                repos = listOf("backend"),
                fixBranch = "ACME-2-AI-fix",
                reviewersFrontend = "",
                commitFixReport = true,
            )

        assertTrue(!p.contains("RECENT JIRA COMMENTS"))
    }

    @Test
    fun `bugfix prompt lists downloaded screenshots as files to inspect`() {
        val p =
            PhasePromptBuilder.buildBugFixPrompt(
                bugKey = "ACME-2",
                bugSummary = "Broken link",
                bugDescription = "steps",
                taskBranch = "ACME-1-AI-x",
                repos = listOf("backend"),
                fixBranch = "ACME-2-AI-fix",
                reviewersFrontend = "",
                screenshotPaths = listOf("/repos/.bugfix-scratch/ACME-2-r0/shot.png"),
                commitFixReport = true,
            )

        assertTrue(p.contains("QA SCREENSHOTS"))
        assertTrue(p.contains("/repos/.bugfix-scratch/ACME-2-r0/shot.png"))
        assertTrue(p.lines().any { it == "CONTEXT:" }, "template must stay flush-left with screenshots present")
    }

    @Test
    fun `bugfix prompt carries rework context with previous PR and fix report`() {
        val p =
            PhasePromptBuilder.buildBugFixPrompt(
                bugKey = "ACME-2",
                bugSummary = "Broken link",
                bugDescription = "steps",
                taskBranch = "ACME-1-AI-x",
                repos = listOf("backend"),
                fixBranch = "ACME-2-AI-fix-r1",
                reviewersFrontend = "",
                rework =
                    PhasePromptBuilder.ReworkContext(
                        attempt = 1,
                        previousPrUrls = listOf("https://github.com/o/r/pull/1260"),
                        previousFixReport = "# Fix report — ACME-2\nRoot cause: missing null check",
                        humanComments = listOf("please re-read the jira description"),
                    ),
                commitFixReport = true,
            )

        assertTrue(p.contains("REWORK ATTEMPT #1"))
        assertTrue(p.contains("https://github.com/o/r/pull/1260"))
        assertTrue(p.contains("missing null check"))
        assertTrue(p.contains("please re-read the jira description"))
        assertTrue(p.lowercase().contains("not actually fixed"))
        assertTrue(p.lines().any { it == "CONTEXT:" }, "template must stay flush-left with rework context present")
    }

    @Test
    fun `bugfix prompt omits rework context on the first attempt`() {
        val p =
            PhasePromptBuilder.buildBugFixPrompt(
                bugKey = "ACME-2",
                bugSummary = "Broken link",
                bugDescription = "steps",
                taskBranch = "ACME-1-AI-x",
                repos = listOf("backend"),
                fixBranch = "ACME-2-AI-fix",
                reviewersFrontend = "",
                commitFixReport = true,
            )

        assertTrue(!p.contains("REWORK ATTEMPT"))
    }

    @Test
    fun `rework block truncates an oversized fix report`() {
        val report = "r".repeat(5_000)
        val p =
            PhasePromptBuilder.buildBugFixPrompt(
                bugKey = "ACME-2",
                bugSummary = "Broken link",
                bugDescription = "steps",
                taskBranch = "ACME-1-AI-x",
                repos = listOf("backend"),
                fixBranch = "ACME-2-AI-fix-r1",
                reviewersFrontend = "",
                rework = PhasePromptBuilder.ReworkContext(1, emptyList(), report, emptyList()),
                commitFixReport = true,
            )

        assertTrue(p.contains("r".repeat(4_000)))
        assertTrue(!p.contains("r".repeat(4_001)))
    }

    @Test
    fun `bugfix prompt truncates an oversized comment`() {
        val long = "x".repeat(3_000)
        val p =
            PhasePromptBuilder.buildBugFixPrompt(
                bugKey = "ACME-2",
                bugSummary = "Broken link",
                bugDescription = "steps",
                taskBranch = "ACME-1-AI-x",
                repos = listOf("backend"),
                fixBranch = "ACME-2-AI-fix",
                reviewersFrontend = "",
                jiraComments =
                    listOf(
                        com.synder.cruise.integration.jira
                            .JiraComment("QA", null, long),
                    ),
                commitFixReport = true,
            )

        assertTrue(p.contains("x".repeat(2_000)))
        assertTrue(!p.contains("x".repeat(2_001)))
    }

    @Test
    fun `bugfix prompt skips checkout and pull when the workspace is pre-prepared`() {
        val p =
            PhasePromptBuilder.buildBugFixPrompt(
                bugKey = "ACME-2",
                bugSummary = "b",
                bugDescription = "steps",
                taskBranch = "ACME-1-AI-x",
                repos = listOf("backend"),
                fixBranch = "ACME-2-AI-fix",
                reviewersFrontend = "",
                commitFixReport = true,
            )

        assertTrue(p.contains("ALREADY on the correct base"))
        assertTrue(!p.contains("`git pull`"), "pre-prepared workspace must not instruct pulling")
        assertTrue(p.contains("git checkout -B ACME-2-AI-fix"))
    }
}
