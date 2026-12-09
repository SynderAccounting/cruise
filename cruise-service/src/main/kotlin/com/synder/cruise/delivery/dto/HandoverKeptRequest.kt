package com.synder.cruise.delivery.dto

/** Replace in Jira ([replace] true) or Keep as it is (false), for a hand-over field left as a person wrote it. */
data class HandoverKeptRequest(
    val replace: Boolean? = null,
)
