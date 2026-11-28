package com.synder.cruise.integration.github

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.junit.jupiter.MockitoExtension

/**
 * Nothing to probe, nothing to read an organization for: a person in no organization yet — or one whose
 * organization is not set — testing a token with no repositories configured must get OK, not the sentence that
 * tells them to set an organization they have no say over.
 */
@ExtendWith(MockitoExtension::class)
class GitHubAccessProbeTest {
    @Mock lateinit var gitHubClient: GitHubClient

    @Mock lateinit var repoScope: GitHubRepoScope

    private val probe by lazy { GitHubAccessProbe(gitHubClient, repoScope) }

    @Test
    fun `no repositories to probe is an empty result, and the organization is never read for it`() {
        val result = probe.unreadable("token", emptyList())

        assertTrue(result.isEmpty())
        verifyNoInteractions(repoScope)
        verify(gitHubClient, never()).repoAccessStatus(anyString(), anyString(), anyString())
    }

    @Test
    fun `a list of only blank repository names is the same as none`() {
        val result = probe.unreadable("token", listOf("", "   "))

        assertTrue(result.isEmpty())
        verifyNoInteractions(repoScope)
    }
}
