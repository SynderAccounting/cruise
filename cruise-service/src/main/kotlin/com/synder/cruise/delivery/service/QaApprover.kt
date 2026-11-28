package com.synder.cruise.delivery.service

/** A person an approval is credited to: their email as their account has it, their name, and the roles they hold in the task's project. */
data class QaApprover(
    val email: String,
    val name: String,
    val roles: Set<String>,
)
