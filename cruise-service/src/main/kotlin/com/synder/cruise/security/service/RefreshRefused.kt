package com.synder.cruise.security.service

/** A refresh refused by its session ([RefreshSessionsService]): the caller signs in again. */
class RefreshRefused(
    message: String,
) : IllegalArgumentException(message)
