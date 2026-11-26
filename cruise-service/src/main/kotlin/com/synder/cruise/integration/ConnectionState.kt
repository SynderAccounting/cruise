package com.synder.cruise.integration

/** Whether a connection works now and, when it does not and its check could say, why. */
data class ConnectionState(
    val up: Boolean,
    val reason: String? = null,
)
