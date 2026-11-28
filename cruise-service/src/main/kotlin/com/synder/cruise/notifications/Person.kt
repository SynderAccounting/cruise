package com.synder.cruise.notifications

/** A person an event names: as much as Cruise knows of them. */
data class Person(
    val jiraAccountId: String? = null,
    val email: String? = null,
)
