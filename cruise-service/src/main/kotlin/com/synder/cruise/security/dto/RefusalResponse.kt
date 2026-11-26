package com.synder.cruise.security.dto

/** A refusal with its reason's code, in the API's error shape — as the request filter answers a project out of reach. */
data class RefusalResponse(
    val message: String,
    val code: String,
    val errors: Map<String, String>? = null,
)
