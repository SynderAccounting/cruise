package com.synder.cruise.delivery.service

/**
 * No session slot is free: every server slot is in use, or ([organization]) the organization holds as many as its own
 * [limit] allows. A 409; the message starts with "No free session slot", which the command line looks for.
 */
class NoFreeSessionSlot(
    limit: Int,
    val organization: Boolean = false,
) : IllegalStateException("No free session slot: ${reasonOf(limit, organization)}.") {
    /** The limit that refused it, without the leading words. */
    val reason: String = reasonOf(limit, organization)

    private companion object {
        fun reasonOf(
            limit: Int,
            organization: Boolean,
        ): String =
            when {
                organization && limit == 1 -> "your organization's 1 concurrent session is in use"
                organization -> "your organization's $limit concurrent sessions are in use"
                limit == 1 -> "the server's only session slot is in use"
                else -> "all $limit session slots of the server are in use"
            }
    }
}
