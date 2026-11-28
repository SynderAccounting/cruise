package com.synder.cruise.shared.dto

data class ErrorResponseDto(
    val message: String,
    val errors: Map<String, String>? = null,
)
