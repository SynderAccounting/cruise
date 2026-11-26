package com.synder.cruise.delivery.service

/**
 * A Chat turn refused because its organization has [cap] turns running already
 * (`delivery.chat-turns-per-organization`): a conflict with what runs now, a 409 whose sentence the page shows the
 * person who sent the message.
 */
class ChatTurnsBusy(
    cap: Int,
) : IllegalStateException(
        if (cap == 1) {
            "1 chat reply is already running in your organization — send again when it finishes"
        } else {
            "$cap chat replies are already running in your organization — send again when one finishes"
        },
    )
