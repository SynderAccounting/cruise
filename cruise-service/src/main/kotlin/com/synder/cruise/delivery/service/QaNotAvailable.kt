package com.synder.cruise.delivery.service

/**
 * QA work asked where there is no QA: a 409 that says which switch is off — the organization's ([MESSAGE]) or
 * the project's ([OFF_FOR_PROJECT]).
 */
class QaNotAvailable(
    message: String = MESSAGE,
) : IllegalStateException(message) {
    companion object {
        const val MESSAGE = "QA is not available for this organization"
        const val OFF_FOR_PROJECT = "QA is switched off for this project"
    }
}
