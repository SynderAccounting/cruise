package com.synder.cruise.delivery.service

/**
 * A start refused because the task is somebody else's for now (a start being prepared, a teardown under way): a 409
 * with nothing taken or written. Background work that meets one leaves the task to whoever has it.
 */
open class StartRefusedForNow(
    message: String,
) : IllegalStateException(message)
