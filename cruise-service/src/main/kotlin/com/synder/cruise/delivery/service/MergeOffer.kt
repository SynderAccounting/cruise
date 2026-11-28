package com.synder.cruise.delivery.service

import com.synder.cruise.integration.github.MergeMethod

/** What the task page offers a caller of merging: the project's method, whether the branch goes, and why each pull request may not be merged now. */
data class MergeOffer(
    val method: MergeMethod,
    val deletesBranch: Boolean,
    /** Repository to why its pull request may not be merged now; absent when it is ready. */
    val refusals: Map<String, String>,
)
