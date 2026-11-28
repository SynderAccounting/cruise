package com.synder.cruise.delivery.service

/** What pressing Merge conflicts did: whether a session — or an agent's round — started, and what to tell the person. */
data class MergeConflictsOutcome(
    val started: Boolean,
    val message: String,
)
