package com.synder.cruise.integration.github

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class GitHubCiStateTest {
    @Test
    fun `failure when combined status is failure`() {
        assertEquals(CiState.FAILURE, GitHubClient.deriveCiState("failure", 1, emptyList()))
    }

    @Test
    fun `failure when any check conclusion failed`() {
        assertEquals(CiState.FAILURE, GitHubClient.deriveCiState("success", 1, listOf("success", "failure")))
    }

    @Test
    fun `pending when a commit status is pending`() {
        assertEquals(CiState.PENDING, GitHubClient.deriveCiState("pending", 2, emptyList()))
    }

    @Test
    fun `pending when a check run has not completed`() {
        assertEquals(CiState.PENDING, GitHubClient.deriveCiState("success", 1, listOf("pending")))
    }

    @Test
    fun `success when combined success and checks pass`() {
        assertEquals(CiState.SUCCESS, GitHubClient.deriveCiState("success", 1, listOf("success")))
    }

    @Test
    fun `none when there are no statuses and no checks (pending with zero statuses is the GitHub default)`() {
        assertEquals(CiState.NONE, GitHubClient.deriveCiState("pending", 0, emptyList()))
    }

    @Test
    fun `failure takes precedence over pending and success`() {
        assertEquals(CiState.FAILURE, GitHubClient.deriveCiState("pending", 2, listOf("failure", "pending", "success")))
    }
}
