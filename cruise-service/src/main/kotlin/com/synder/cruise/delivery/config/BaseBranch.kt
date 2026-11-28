package com.synder.cruise.delivery.config

/**
 * The branch a project's task branches start from and its pull requests go to — `delivery.base-branch`, a project's setting
 * (Project settings → Repositories & branches). The one place it is read.
 *
 * It has no fallback: the code's old default was one organization's branch name, which another's repositories need not
 * have. A missing row and one saved blank are the same — not set. A phase does not start without it ([require], [NOT_SET]:
 * a 409 in a request), wherever it would run; what only tidies up or reads beside the work — a refresh's fast-forward, the
 * janitor's parking of a clone, a snapshot's commit of the base — does nothing for a project that named none ([of]).
 * The first organization's projects have their own rows, so nothing changes for them.
 */
object BaseBranch {
    /** What a phase start says while the base branch is not set. */
    const val NOT_SET = "Set the base branch in Project settings → Repositories & branches"

    /** The base branch of the work running now; null when it is not set — no row, or one saved blank. */
    fun of(settings: DeliverySettingsResolver): String? {
        // Typed nullable on purpose: a mocked resolver answers null for a read nobody stubbed.
        val value: String? = settings.getString(DeliverySettingKeys.BASE_BRANCH, "")
        return value?.trim()?.takeIf { it.isNotEmpty() }
    }

    /** The base branch of the work running now; throws [IllegalStateException] with [NOT_SET] while it is not set. */
    fun require(settings: DeliverySettingsResolver): String = of(settings) ?: throw IllegalStateException(NOT_SET)
}
