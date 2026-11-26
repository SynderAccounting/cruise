package com.synder.cruise.delivery.service

/** A local start the open project may not make on this server; answered 409 with its sentence. */
class LocalSessionRefused(
    message: String,
) : IllegalStateException(message)
