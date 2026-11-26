package com.synder.cruise.integration.github

/** Overall CI state for a commit/branch, derived from combined commit statuses + check-runs. */
enum class CiState {
    SUCCESS,
    FAILURE,
    PENDING,
    NONE,
}
