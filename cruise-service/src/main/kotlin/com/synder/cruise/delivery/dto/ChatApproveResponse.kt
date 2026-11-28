package com.synder.cruise.delivery.dto

data class ChatApproveResponse(
    val message: String,
    /** A follow-up link where relevant (brief download, new task) — null otherwise. */
    val link: String? = null,
)
