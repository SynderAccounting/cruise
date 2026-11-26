package com.synder.cruise.shared.dto

/** An error answer with the reason's [code] for the client — the shape `writeApiError` writes when it has one. */
data class CodedErrorResponseDto(
    val message: String,
    val code: String,
    val errors: Map<String, String>? = null,
)
