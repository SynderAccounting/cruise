package com.synder.cruise.delivery.service

/** Parsed components of a GitHub pull-request URL. */
data class ParsedPrUrl(
    val org: String,
    val repo: String,
    val number: Int,
)
