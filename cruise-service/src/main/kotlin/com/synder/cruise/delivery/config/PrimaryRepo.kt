package com.synder.cruise.delivery.config

/**
 * The repository a project works on first — `delivery.primary-repo`, a project's setting (Project settings → Repositories &
 * branches): a task's repositories run in its order, the primary one first, and the phase documents live in its branch.
 * The one place it is read.
 *
 * It has no fallback: the code's old default was one organization's repository, which no other has. A missing row and one
 * saved blank are the same — not set. A phase does not start without it ([require], [NOT_SET]: a 409 in a request); what
 * only orders a task's repositories — its card, its documents, the next repository of a run already under way — puts none
 * first while it is unset ([orderOf]).
 */
object PrimaryRepo {
    /** What a phase start says while the primary repository is not set. */
    const val NOT_SET = "Set the primary repository in Project settings → Repositories & branches"

    /** The primary repository of the work running now; null when it is not set — no row, or one saved blank. */
    fun of(settings: DeliverySettingsResolver): String? {
        // Typed nullable on purpose: a mocked resolver answers null for a read nobody stubbed.
        val value: String? = settings.getString(DeliverySettingKeys.PRIMARY_REPO, "")
        return value?.trim()?.takeIf { it.isNotEmpty() }
    }

    /** The primary repository of the work running now; throws [IllegalStateException] with [NOT_SET] while it is not set. */
    fun require(settings: DeliverySettingsResolver): String = of(settings) ?: throw IllegalStateException(NOT_SET)

    /**
     * The repository a task's repositories are ordered by ([com.synder.cruise.delivery.domain.DeliveryTask.targetsSorted]):
     * the primary one, or — while it is not set — none, every repository in alphabetical order.
     */
    fun orderOf(settings: DeliverySettingsResolver): String = of(settings).orEmpty()
}
