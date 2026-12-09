package com.synder.cruise.delivery.needshuman.service

import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.needshuman.domain.NeedsHumanDecision
import com.synder.cruise.delivery.needshuman.domain.NeedsHumanFlag
import com.synder.cruise.delivery.needshuman.domain.NeedsHumanReason
import com.synder.cruise.delivery.needshuman.dto.NeedsHumanView
import com.synder.cruise.delivery.needshuman.repository.NeedsHumanFlagRepository
import java.util.UUID
import org.springframework.stereotype.Component

/** The flags nobody settled of a list of cards, read in one statement for the whole list. */
@Component
class NeedsHumanCards(
    private val flags: NeedsHumanFlagRepository,
) {
    fun of(tasks: List<DeliveryTask>): Map<UUID, List<NeedsHumanView>> {
        val ids = tasks.mapNotNull { it.id }
        if (ids.isEmpty()) return emptyMap()
        return flags.findByTaskIdInAndClearedAtIsNullOrderByCreatedAtAsc(ids).groupBy({ it.taskId }, ::view)
    }

    /** How many times a person let Cruise go on past a pull request's round limit, by task and then by repository and number. */
    fun roundLimitsPassed(tasks: List<DeliveryTask>): Map<UUID, Map<Pair<String?, Int?>, Int>> {
        val ids = tasks.mapNotNull { it.id }
        if (ids.isEmpty()) return emptyMap()
        return flags
            .findByTaskIdInAndReasonAndDecision(ids, NeedsHumanReason.REVIEW_ROUND_LIMIT, NeedsHumanDecision.CONTINUE)
            .groupBy { it.taskId }
            .mapValues { (_, settled) -> settled.groupingBy { it.repo to it.prNumber }.eachCount() }
    }

    companion object {
        fun view(flag: NeedsHumanFlag): NeedsHumanView =
            NeedsHumanView(
                id = flag.id.toString(),
                reason = flag.reason.name,
                title = flag.reason.title,
                detail = flag.detail,
                repo = flag.repo,
                prNumber = flag.prNumber,
                raisedBy = flag.raisedBy,
                raisedAt = flag.createdAt,
            )
    }
}
