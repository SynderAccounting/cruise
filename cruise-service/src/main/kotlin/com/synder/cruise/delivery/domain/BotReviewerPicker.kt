package com.synder.cruise.delivery.domain

import kotlin.random.Random

/**
 * Which review bots may be asked early on one pull request, and in what order they are tried.
 *
 * Random rather than the list's order, so the bots share the work; the caller asks them one at a time down this order
 * until it has as many as it wants, so a bot GitHub refuses costs its place and not the request.
 */
object BotReviewerPicker {
    /**
     * [pool] — the "Bot PR reviewers" setting's logins, as typed — without [exclude] (the portal's own account, which may
     * have opened the pull request, and whoever was asked already), in [random]'s order. Compared without case or a
     * leading `@`, as GitHub compares logins.
     */
    fun order(
        pool: Collection<String>,
        exclude: Collection<String>,
        random: Random,
    ): List<String> {
        val excluded = exclude.map(::normalised).toSet()
        return pool
            .map { it.trim().removePrefix("@") }
            .filter { it.isNotEmpty() && normalised(it) !in excluded }
            .distinctBy(::normalised)
            .shuffled(random)
    }

    private fun normalised(login: String): String = login.trim().removePrefix("@").lowercase()
}
