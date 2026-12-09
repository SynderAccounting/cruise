package com.synder.cruise.delivery.service

/**
 * GitHub logins as review bots are told apart: an app's account answers as `name[bot]` where a setting, or a review request,
 * names it `name`, and people type an `@` before a login out of habit.
 */
internal object ReviewLogins {
    fun key(login: String): String =
        login
            .trim()
            .removePrefix("@")
            .removeSuffix("[bot]")
            .lowercase()

    fun same(
        a: String,
        b: String,
    ): Boolean = key(a) == key(b)
}
