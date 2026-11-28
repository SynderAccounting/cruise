package com.synder.cruise.shared.exception

import java.time.Duration

/** The caller has used up its budget for now and may call again in [retryAfter]: answered 429 with `Retry-After`. */
class TooManyRequestsException(
    val retryAfter: Duration,
) : RuntimeException("Too many requests; retry in $retryAfter")
