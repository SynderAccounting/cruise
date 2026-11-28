package com.synder.cruise.security.dto

/** The one-time code a confirmed sign-in is handed to the browser with, as `/oauth2/callback` takes one. */
data class SignInCodeResponse(
    val code: String,
)
