package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.integration.CredentialResolver
import com.synder.cruise.integration.github.CiState
import com.synder.cruise.integration.github.GitHubClient
import com.synder.cruise.integration.github.GitHubPr
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`

class PrStatusReaderTest {
    private val gitHubClient = mock(GitHubClient::class.java)
    private val reader = PrStatusReader(gitHubClient)

    private fun pr(
        state: String = "open",
        merged: Boolean = false,
        mergeable: Boolean? = true,
    ) = GitHubPr(
        number = 7,
        title = "t",
        state = state,
        headRef = "ACME-1-AI-x",
        baseRef = "production",
        user = "dev",
        assignees = emptyList(),
        mergeable = mergeable,
        merged = merged,
    )

    @Test
    fun `an open pull request gets its conflicts, review threads and build`() {
        `when`(gitHubClient.getCiState("Org", "core", "ACME-1-AI-x")).thenReturn(CiState.FAILURE)
        `when`(gitHubClient.countUnresolvedReviewThreads("Org", "core", 7)).thenReturn(2)

        val status = reader.read("Org", "core", "ACME-1-AI-x", pr(mergeable = false))

        assertThat(status).isEqualTo(PrStatus(PrState.OPEN, conflicts = true, unresolvedThreads = 2, ciState = CiState.FAILURE))
    }

    @Test
    fun `mergeability GitHub has not worked out yet is not known, never no`() {
        val status = reader.read("Org", "core", "ACME-1-AI-x", pr(mergeable = null))

        assertThat(status.conflicts).isNull()
    }

    @Test
    fun `a merged pull request is merged, and nothing else is read`() {
        val status = reader.read("Org", "core", "ACME-1-AI-x", pr(state = "closed", merged = true, mergeable = null))

        assertThat(status.state).isEqualTo(PrState.MERGED)
        assertThat(status.conflicts).isNull()
        verify(gitHubClient, never()).getCiState(anyString(), anyString(), anyString())
        verify(gitHubClient, never()).countUnresolvedReviewThreads(anyString(), anyString(), anyInt())
    }

    @Test
    fun `a pull request closed without merging is closed`() {
        val status = reader.read("Org", "core", "ACME-1-AI-x", pr(state = "closed"))

        assertThat(status.state).isEqualTo(PrState.CLOSED)
        assertThat(status.conflicts).isNull()
        verify(gitHubClient, never()).getCiState(anyString(), anyString(), anyString())
        verify(gitHubClient, never()).countUnresolvedReviewThreads(anyString(), anyString(), anyInt())
    }

    @Test
    fun `a failed build read costs only the build`() {
        `when`(gitHubClient.getCiState(anyString(), anyString(), anyString())).thenThrow(RuntimeException("502 Bad Gateway"))
        `when`(gitHubClient.countUnresolvedReviewThreads("Org", "core", 7)).thenReturn(0)

        val status = reader.read("Org", "core", "ACME-1-AI-x", pr())

        assertThat(status.ciState).isNull()
        assertThat(status.unresolvedThreads).isEqualTo(0)
        assertThat(status.problems).containsExactly("core PR #7: could not read CI: 502 Bad Gateway")
    }

    @Test
    fun `a failed threads read costs only the threads`() {
        `when`(gitHubClient.getCiState("Org", "core", "ACME-1-AI-x")).thenReturn(CiState.SUCCESS)
        `when`(gitHubClient.countUnresolvedReviewThreads("Org", "core", 7))
            .thenThrow(RuntimeException("GraphQL reviewThreads failed: timeout"))

        val status = reader.read("Org", "core", "ACME-1-AI-x", pr())

        assertThat(status.unresolvedThreads).isNull()
        assertThat(status.ciState).isEqualTo(CiState.SUCCESS)
        assertThat(status.conflicts).isFalse()
        assertThat(status.problems)
            .containsExactly("core PR #7: could not read review threads: GraphQL reviewThreads failed: timeout")
    }

    @Test
    fun `a pull request that could not be read leaves everything unknown`() {
        val status = reader.read("Org", "core", "ACME-1-AI-x", null)

        assertThat(status).isEqualTo(PrStatus(state = null, conflicts = null, unresolvedThreads = null, ciState = null))
        verify(gitHubClient, never()).getCiState(anyString(), anyString(), anyString())
        verify(gitHubClient, never()).countUnresolvedReviewThreads(anyString(), anyString(), anyInt())
    }

    @Test
    fun `the reads go out under the portal's token, not the owner's`() {
        val tokens = mutableListOf<String?>()
        `when`(gitHubClient.getCiState(anyString(), anyString(), anyString())).thenAnswer {
            tokens += CredentialResolver.overrideOf("GITHUB_TOKEN")
            CiState.SUCCESS
        }
        `when`(gitHubClient.countUnresolvedReviewThreads(anyString(), anyString(), anyInt())).thenAnswer {
            tokens += CredentialResolver.overrideOf("GITHUB_TOKEN")
            0
        }

        CredentialResolver.withCredentials(mapOf("GITHUB_TOKEN" to "ghp_owner")) {
            reader.read("Org", "core", "ACME-1-AI-x", pr())
        }

        assertThat(tokens).isEqualTo(listOf(null, null))
    }

    @Test
    fun `the snapshot lands on the target as names`() {
        val target = DeliveryRepoTarget(taskId = UUID.randomUUID(), repo = "core", branch = "ACME-1-AI-x")

        PrStatus(PrState.OPEN, conflicts = false, unresolvedThreads = 3, ciState = CiState.PENDING).applyTo(target)

        assertThat(target.prState).isEqualTo("OPEN")
        assertThat(target.prConflicts).isFalse()
        assertThat(target.prUnresolvedThreads).isEqualTo(3)
        assertThat(target.prCiState).isEqualTo("PENDING")
    }
}
