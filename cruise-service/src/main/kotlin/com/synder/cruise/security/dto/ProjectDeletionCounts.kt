package com.synder.cruise.security.dto

data class ProjectDeletionCounts(
    val tasks: Long,
    val bugFixes: Long,
    val repositories: Long,
    val agents: Long,
    val chats: Long,
    val snapshots: Long,
)
