package com.synder.cruise.delivery.github

import com.synder.cruise.integration.github.GitHubIssueRef

/**
 * The cross-references in a tracker item that say which other items are the same work.
 *
 * [github] and [jira] are the strong ones — explicit enough to link on by themselves: a GitHub issue's address or
 * `org/repo#123`; the project's Jira key in a GitHub issue's title, or a Jira issue's address. [weak] are mentions in passing
 * — a Jira key in a GitHub issue's text, a bare `#123` — that only earn a line in the task's log.
 */
data class TrackerRefs(
    val github: Set<GitHubIssueRef> = emptySet(),
    val jira: Set<String> = emptySet(),
    val weak: Set<String> = emptySet(),
) {
    val none: Boolean get() = github.isEmpty() && jira.isEmpty()

    companion object {
        /** A GitHub issue's address anywhere in a text. */
        private val GITHUB_ADDRESS = Regex("""https?://[^\s/]+/[A-Za-z0-9][A-Za-z0-9-]*/[A-Za-z0-9._-]+/issues/\d+""")

        /** `org/repo#123` standing on its own in a text. */
        private val GITHUB_SHORT = Regex("""(?<![\w/.-])[A-Za-z0-9][A-Za-z0-9-]*/[A-Za-z0-9._-]+#\d+\b""")

        /** A bare `#123` — which issue it means depends on where it was written, so it is never linked on. */
        private val BARE_NUMBER = Regex("""(?<![\w/])#\d+\b""")

        /**
         * The references in a Jira issue: the GitHub issues its text and its Web links ([remoteLinks]) name. A Jira issue
         * naming another Jira issue is Jira's own linking and no business of this.
         */
        fun inJiraIssue(
            description: String?,
            remoteLinks: List<String>,
        ): TrackerRefs {
            val texts = listOfNotNull(description) + remoteLinks
            return TrackerRefs(github = texts.flatMap(::githubIssuesIn).toSet())
        }

        /**
         * The references in a GitHub issue to the project's Jira issues ([jiraKey], the project's Jira project key; none, no
         * Jira reference counts): its key in the issue's [title], or a Jira issue's address in its [body], links; the key in
         * the body alone, or a bare `#n`, is a mention.
         */
        fun inGitHubIssue(
            title: String,
            body: String?,
            jiraKey: String?,
        ): TrackerRefs {
            val text = body.orEmpty()
            val key = jiraKey?.trim()?.takeIf { it.isNotEmpty() }
            if (key == null) return TrackerRefs(weak = BARE_NUMBER.findAll("$title\n$text").map { it.value }.toSet())
            val keyPattern = Regex("""(?<![A-Za-z0-9])${Regex.escape(key)}-\d+(?!\d)""")
            val address = Regex("""https?://[^\s/]+/browse/(${Regex.escape(key)}-\d+)(?!\d)""")
            val inTitle = keyPattern.findAll(title).map { it.value }.toSet()
            val byAddress = address.findAll(text).map { it.groupValues[1] }.toSet()
            val strong = inTitle + byAddress
            val mentioned = keyPattern.findAll(text).map { it.value }.toSet() - strong
            val bare = BARE_NUMBER.findAll("$title\n$text").map { it.value }.toSet()
            return TrackerRefs(jira = strong, weak = mentioned + bare)
        }

        private fun githubIssuesIn(text: String): List<GitHubIssueRef> =
            (GITHUB_ADDRESS.findAll(text) + GITHUB_SHORT.findAll(text)).mapNotNull { GitHubIssueRef.parse(it.value) }.toList()
    }
}
