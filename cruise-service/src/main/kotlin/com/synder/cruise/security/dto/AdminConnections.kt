package com.synder.cruise.security.dto

/** Whether each of its connections is set: presence only, never a value. */
data class AdminConnections(
    val jira: AdminConnection,
    val github: AdminConnection,
    val slack: AdminConnection,
    val claude: AdminConnection,
)
