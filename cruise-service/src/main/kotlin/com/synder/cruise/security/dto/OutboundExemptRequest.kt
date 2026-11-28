package com.synder.cruise.security.dto

/** Whether an organization's work may reach any address, not only public https ones. */
data class OutboundExemptRequest(
    val enabled: Boolean? = null,
)
