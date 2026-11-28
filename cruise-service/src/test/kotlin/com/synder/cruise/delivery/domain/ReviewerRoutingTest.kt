package com.synder.cruise.delivery.domain

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * Who to ask for a review, given what the pull request actually changed.
 *
 * The repositories that hold both halves keep them in packages (`frontend/`, the rest), so a pull request
 * that only touches the frontend has nothing in it for the backend reviewers — asking them anyway is how a
 * review request becomes noise people learn to ignore.
 */
class ReviewerRoutingTest {
    private val frontendPaths = setOf("frontend", "ui")
    private val repoReviewers = listOf("alice", "bob")
    private val frontendReviewers = listOf("carol")

    @Test
    fun `a frontend-only change asks the frontend reviewers alone`() {
        val asked = route(listOf("accounting/frontend/src/App.tsx", "accounting/frontend/src/x.ts"))

        assertThat(asked).containsExactly("carol")
    }

    @Test
    fun `a mixed change asks both`() {
        val asked = route(listOf("accounting/frontend/src/App.tsx", "accounting/src/main/kotlin/X.kt"))

        assertThat(asked).containsExactly("alice", "bob", "carol")
    }

    @Test
    fun `a change with no frontend in it asks the repository's reviewers`() {
        val asked = route(listOf("accounting/src/main/kotlin/X.kt"))

        assertThat(asked).containsExactly("alice", "bob")
    }

    /** A repository that is frontend all the way down has no such folder — its map entry already names them. */
    @Test
    fun `a repository without the folder is untouched by the rule`() {
        val asked = route(listOf("src/App.tsx", "src/main.ts"))

        assertThat(asked).containsExactly("alice", "bob")
    }

    @Test
    fun `the folder is matched as a path segment, at any depth and in any case`() {
        assertThat(ReviewerRouting.isFrontend("frontend/src/x.ts", frontendPaths)).isTrue()
        assertThat(ReviewerRouting.isFrontend("accounting/Frontend/src/x.ts", frontendPaths)).isTrue()
        assertThat(ReviewerRouting.isFrontend("apps/ui/src/x.ts", frontendPaths)).isTrue()
        // A folder NAMED frontend, not a file or a folder that merely starts with it.
        assertThat(ReviewerRouting.isFrontend("frontend-tools/src/x.ts", frontendPaths)).isFalse()
        assertThat(ReviewerRouting.isFrontend("docs/frontend.md", frontendPaths)).isFalse()
    }

    /** An entry with a slash in it is a path prefix — for a repository whose frontend sits somewhere odd. */
    @Test
    fun `an entry with a slash is matched as a prefix`() {
        val paths = setOf("apps/web")

        assertThat(ReviewerRouting.isFrontend("apps/web/src/x.ts", paths)).isTrue()
        assertThat(ReviewerRouting.isFrontend("apps/server/src/X.kt", paths)).isFalse()
    }

    /** Nothing configured is today's behaviour, and must stay it. */
    @Test
    fun `no frontend folders configured changes nothing`() {
        val asked =
            ReviewerRouting.reviewersFor(
                repoReviewers = repoReviewers,
                frontendReviewers = frontendReviewers,
                changedFiles = listOf("accounting/frontend/src/App.tsx"),
                frontendPaths = emptySet(),
            )

        assertThat(asked).containsExactly("alice", "bob")
    }

    /**
     * The file list is unknown — GitHub could not be read. Narrowing the request on a guess would quietly
     * drop reviewers, so an unknown change is treated as any other non-frontend one.
     */
    @Test
    fun `an unknown file list asks the repository's reviewers`() {
        val asked = route(emptyList())

        assertThat(asked).containsExactly("alice", "bob")
    }

    /** Frontend-only, but nobody is configured to review frontend: better the wrong people than nobody. */
    @Test
    fun `a frontend-only change with no frontend reviewers falls back to the repository's`() {
        val asked =
            ReviewerRouting.reviewersFor(
                repoReviewers = repoReviewers,
                frontendReviewers = emptyList(),
                changedFiles = listOf("accounting/frontend/src/App.tsx"),
                frontendPaths = frontendPaths,
            )

        assertThat(asked).containsExactly("alice", "bob")
    }

    @Test
    fun `somebody on both lists is asked once`() {
        val asked =
            ReviewerRouting.reviewersFor(
                repoReviewers = listOf("alice", "carol"),
                frontendReviewers = listOf("@Carol"),
                changedFiles = listOf("frontend/x.ts", "src/main/kotlin/X.kt"),
                frontendPaths = frontendPaths,
            )

        assertThat(asked).containsExactly("alice", "carol")
    }

    private fun route(changedFiles: List<String>) =
        ReviewerRouting.reviewersFor(
            repoReviewers = repoReviewers,
            frontendReviewers = frontendReviewers,
            changedFiles = changedFiles,
            frontendPaths = frontendPaths,
        )
}
