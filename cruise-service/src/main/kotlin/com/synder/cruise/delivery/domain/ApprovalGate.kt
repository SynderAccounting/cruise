package com.synder.cruise.delivery.domain

/**
 * Whether pull requests have cleared review well enough for the portal to act on its own.
 *
 * Two conditions, not one. The count says the reviewers are satisfied; the human check says somebody whose
 * judgement is trusted is among them — bot reviewers approve exactly as people do and are not trusted yet,
 * and they are ordinary GitHub user accounts, so only a configured list can tell them apart.
 *
 * An empty [bots] list is the behaviour that shipped before this existed, down to approvers nobody has
 * recorded yet counting: the setting is filled after deploy, and until then nothing may change.
 */
object ApprovalGate {
    fun approved(
        targets: List<DeliveryRepoTarget>,
        threshold: Int,
        bots: Set<String>,
    ): Boolean {
        val withPr = targets.filter { it.prUrl != null }
        return withPr.isNotEmpty() && withPr.all { approved(it.approvalCount, it.approvedBy, threshold, bots) }
    }

    /** The same rule for one pull request — the QA fix PRs are not [DeliveryRepoTarget]s. */
    fun approved(
        approvalCount: Int,
        approvedBy: String?,
        threshold: Int,
        bots: Set<String>,
    ): Boolean {
        if (approvalCount < threshold) return false
        val known = normalise(bots)
        if (known.isEmpty()) return true
        return splitLogins(approvedBy).any { normalise(it) !in known }
    }

    /** How many of [approvedBy] are people, for the card to show next to the count. */
    fun humanCount(
        approvedBy: String?,
        bots: Set<String>,
    ): Int {
        val known = normalise(bots)
        return splitLogins(approvedBy).count { normalise(it) !in known }
    }

    private fun splitLogins(raw: String?): List<String> = raw?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() } ?: emptyList()

    /** A hand-typed setting of blanks and bare `@`s is an empty list, not one that matches everybody. */
    private fun normalise(logins: Set<String>): Set<String> = logins.map { normalise(it) }.filter { it.isNotEmpty() }.toSet()

    private fun normalise(login: String): String =
        login
            .trim()
            .removePrefix("@")
            .trim()
            .lowercase()
}
