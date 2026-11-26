package com.synder.cruise.delivery.github.webhook

/** GitHub refused a code or a token: `bad_verification_code` for a used or expired code, 401 for a revoked token. */
class GitHubRefused(
    message: String,
) : RuntimeException(message)
