package com.synder.cruise.integration.github

import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.integration.GitHubApiException
import com.synder.cruise.integration.RetryHelper
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

/**
 * GitHub's merge box counts the review conversations nobody has resolved, and only the GraphQL API knows which
 * those are. These are the pure half of that read: one page of threads, and what makes an answer a failure.
 */
class GitHubReviewThreadsTest {
    private val mapper = ObjectMapper()

    private fun page(json: String) = GitHubClient.unresolvedThreadsPage(mapper.readTree(json))

    @Test
    fun `counts the threads nobody has resolved`() {
        val result =
            page(
                """
                {"data": {"repository": {"pullRequest": {"reviewThreads": {
                  "pageInfo": {"hasNextPage": false, "endCursor": "c1"},
                  "nodes": [{"isResolved": false}, {"isResolved": true}, {"isResolved": false}]
                }}}}}
                """.trimIndent(),
            )

        assertThat(result.unresolved).isEqualTo(2)
        assertThat(result.nextCursor).isNull()
    }

    @Test
    fun `hands back the cursor while there are more pages`() {
        val result =
            page(
                """
                {"data": {"repository": {"pullRequest": {"reviewThreads": {
                  "pageInfo": {"hasNextPage": true, "endCursor": "Y3Vyc29yOjE="},
                  "nodes": []
                }}}}}
                """.trimIndent(),
            )

        assertThat(result.unresolved).isEqualTo(0)
        assertThat(result.nextCursor).isEqualTo("Y3Vyc29yOjE=")
    }

    @Test
    fun `no cursor means no next page, whatever hasNextPage says`() {
        val result =
            page(
                """
                {"data": {"repository": {"pullRequest": {"reviewThreads": {
                  "pageInfo": {"hasNextPage": true, "endCursor": null},
                  "nodes": []
                }}}}}
                """.trimIndent(),
            )

        assertThat(result.nextCursor).isNull()
    }

    @Test
    fun `a GraphQL error is a failure, never a zero`() {
        val error =
            assertThrows(GitHubApiException::class.java) {
                page(
                    """
                    {"data": {"repository": null},
                     "errors": [{"type": "NOT_FOUND", "message": "Could not resolve to a Repository with the name 'Org/nope'."}]}
                    """.trimIndent(),
                )
            }

        assertThat(error.message).contains("Could not resolve to a Repository")
    }

    /** A typed error says what is wrong with the question: asking again would get the same answer. */
    @Test
    fun `a typed GraphQL error is not asked again`() {
        val error =
            assertThrows(GitHubApiException::class.java) {
                page("""{"data": {"repository": null}, "errors": [{"type": "NOT_FOUND", "message": "Could not resolve to a Repository"}]}""")
            }

        assertThat(RetryHelper.isWorthRetrying(error)).isFalse()
    }

    /** One without a type is GitHub failing to answer — a timeout on its side — which is worth another attempt, as a 5xx is. */
    @Test
    fun `an untyped GraphQL error is asked again`() {
        val error =
            assertThrows(GitHubApiException::class.java) {
                page(
                    """
                    {"data": null,
                     "errors": [{"message": "Something went wrong while executing your query. This may be the result of a timeout."}]}
                    """.trimIndent(),
                )
            }

        assertThat(error.message).contains("Something went wrong while executing your query")
        assertThat(RetryHelper.isWorthRetrying(error)).isTrue()
    }

    @Test
    fun `errors win even when the threads came back`() {
        assertThrows(GitHubApiException::class.java) {
            page(
                """
                {"data": {"repository": {"pullRequest": {"reviewThreads": {
                  "pageInfo": {"hasNextPage": false, "endCursor": "c1"},
                  "nodes": [{"isResolved": false}]
                }}}},
                 "errors": [{"type": "NOT_FOUND", "message": "Could not resolve to a Repository with the name 'Org/nope'."}]}
                """.trimIndent(),
            )
        }
    }

    @Test
    fun `an answer without the pull request is a failure too`() {
        assertThrows(GitHubApiException::class.java) {
            page("""{"data": {"repository": {"pullRequest": null}}}""")
        }
    }

    @Test
    fun `a thread without isResolved is a failure, not a resolved thread`() {
        assertThrows(GitHubApiException::class.java) {
            page(
                """
                {"data": {"repository": {"pullRequest": {"reviewThreads": {
                  "pageInfo": {"hasNextPage": false, "endCursor": "c1"},
                  "nodes": [{"isResolved": false}, {}]
                }}}}}
                """.trimIndent(),
            )
        }
    }
}
