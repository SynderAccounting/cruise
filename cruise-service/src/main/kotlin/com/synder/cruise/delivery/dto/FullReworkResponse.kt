package com.synder.cruise.delivery.dto

/** Remote leftovers the operator may want to clean by hand; the local reset always completed. */
data class FullReworkResponse(
    val warnings: List<String>,
)
