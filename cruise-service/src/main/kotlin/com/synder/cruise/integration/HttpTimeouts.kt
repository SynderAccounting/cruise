package com.synder.cruise.integration

import java.time.Duration

/** How long one integration request may take to connect, and to receive its whole answer. */
data class HttpTimeouts(
    val connect: Duration,
    val read: Duration,
)
