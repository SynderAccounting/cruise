package com.synder.cruise.security

import com.synder.cruise.security.domain.DemoAccount

/**
 * A demo account's write to what it may only look at ([DemoAccount]): answered 403 in the coded refusal shape, `{message,
 * code}` ([com.synder.cruise.shared.controller.ErrorHandlingControllerAdvice]) — the code tells a page why, and a client that
 * no fresh token changes the answer.
 */
class DemoAccountRefusal : RuntimeException(DemoAccount.REFUSAL) {
    companion object {
        const val CODE = "DEMO_ACCOUNT"
    }
}
