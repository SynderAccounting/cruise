package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.PhaseStatus
import jakarta.persistence.criteria.CriteriaBuilder
import jakarta.persistence.criteria.Expression
import jakarta.persistence.criteria.Order
import jakarta.persistence.criteria.Predicate
import jakarta.persistence.criteria.Root
import java.time.Instant
import java.time.ZoneOffset
import org.springframework.data.jpa.domain.Specification

object DeliveryTaskSpecs {
    fun of(
        query: DeliveryTaskQuery,
        sort: DeliveryTaskSort = DeliveryTaskSort(),
    ): Specification<DeliveryTask> =
        Specification { root, criteriaQuery, cb ->
            // Ordering lives here, not on the Pageable: PHASE and STATUS are stored as enum strings, and
            // alphabetical is not an order anyone thinks in — a CASE maps them to their pipeline position
            // instead. The count query (resultType Long) must stay order-free, hence the guard.
            if (criteriaQuery?.resultType == DeliveryTask::class.java) {
                criteriaQuery.orderBy(orders(sort, root, cb))
            }

            val predicates = mutableListOf<Predicate>()

            if (query.phases.isNotEmpty()) predicates += root.get<DeliveryPhase>("phase").`in`(query.phases)
            if (query.groups.isNotEmpty()) {
                predicates += root.get<DeliveryPhase>("phase").`in`(query.groups.flatMap { it.phases })
            }
            if (query.phaseStatuses.isNotEmpty()) predicates += root.get<PhaseStatus>("phaseStatus").`in`(query.phaseStatuses)
            if (query.jiraStatuses.isNotEmpty()) predicates += root.get<String>("jiraStatus").`in`(query.jiraStatuses)
            query.queued?.let { predicates += cb.equal(root.get<Boolean>("queued"), it) }
            if (query.issueTypes.isNotEmpty()) predicates += root.get<String>("issueType").`in`(query.issueTypes)
            query.completedIn?.let { days ->
                // Half-open [the first day's first instant, the day after the last one's): nothing on a boundary is counted twice.
                val from = days.start.atStartOfDay(ZoneOffset.UTC).toInstant()
                val until =
                    days.endInclusive
                        .plusDays(1)
                        .atStartOfDay(ZoneOffset.UTC)
                        .toInstant()
                predicates += cb.greaterThanOrEqualTo(root.get("completedAt"), from)
                predicates += cb.lessThan(root.get("completedAt"), until)
            }

            query.search
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?.let { needle ->
                    val like = "%${needle.lowercase()}%"
                    predicates +=
                        cb.or(
                            cb.like(cb.lower(root.get("issueKey")), like),
                            cb.like(cb.lower(root.get("summary")), like),
                        )
                }

            if (query.repos.isNotEmpty()) {
                // EXISTS rather than a join: a join would duplicate a task that targets two matching repos,
                // which would corrupt both the page and its total.
                val sub = criteriaQuery!!.subquery(Long::class.java)
                val target = sub.from(DeliveryRepoTarget::class.java)
                sub.select(cb.literal(1L)).where(
                    cb.equal(target.get<Any>("taskId"), root.get<Any>("id")),
                    target.get<String>("repo").`in`(query.repos),
                )
                predicates += cb.exists(sub)
            }

            query.mine?.let { owner ->
                val email =
                    owner.email
                        ?.trim()
                        ?.lowercase()
                        ?.takeIf { it.isNotEmpty() }
                val name =
                    owner.displayName
                        ?.trim()
                        ?.lowercase()
                        ?.takeIf { it.isNotEmpty() }
                val ownerPredicates = mutableListOf<Predicate>()
                if (email != null) {
                    ownerPredicates += cb.equal(cb.lower(root.get("assigneeEmail")), email)
                    // Jira-synced tasks are started by "jira-sync", so this only matches portal-created ones.
                    ownerPredicates += cb.equal(cb.lower(root.get("startedBy")), email)
                    // A task claimed from the portal is mine even when Jira has it assigned to someone else —
                    // its GitHub work runs under my token, which is the strongest sense of "mine" there is.
                    ownerPredicates += cb.equal(cb.lower(root.get("operatorEmail")), email)
                }
                if (name != null) ownerPredicates += cb.equal(cb.lower(root.get("assignee")), name)
                // Nothing to match on (no email, no name) → no task is "mine", rather than every task.
                predicates += if (ownerPredicates.isEmpty()) cb.disjunction() else cb.or(*ownerPredicates.toTypedArray())
            }

            if (predicates.isEmpty()) cb.conjunction() else cb.and(*predicates.toTypedArray())
        }

    private fun orders(
        sort: DeliveryTaskSort,
        root: Root<DeliveryTask>,
        cb: CriteriaBuilder,
    ): List<Order> {
        val primary: Expression<*> =
            when (sort.key) {
                DeliverySortKey.CREATED -> root.get<Instant>("createdAt")
                // lower(): Jira display names carry whatever capitalization people typed.
                DeliverySortKey.ASSIGNEE -> cb.lower(root.get("assignee"))
                DeliverySortKey.PHASE -> pipelinePosition(root, cb, "phase", DeliveryPhase.entries)
                DeliverySortKey.STATUS -> pipelinePosition(root, cb, "phaseStatus", PhaseStatus.entries)
            }
        val orders = mutableListOf(if (sort.ascending) cb.asc(primary) else cb.desc(primary))
        // Newest first inside equal groups, and a unique tail so paging never shows a row twice.
        if (sort.key != DeliverySortKey.CREATED) orders += cb.desc(root.get<Instant>("createdAt"))
        orders += cb.desc(root.get<Any>("id"))
        return orders
    }

    /** `case x when A then 0 when B then 1 …` — the enum's declaration order IS the pipeline order. */
    private fun <E : Enum<E>> pipelinePosition(
        root: Root<DeliveryTask>,
        cb: CriteriaBuilder,
        attribute: String,
        values: List<E>,
    ): Expression<Int> =
        values
            .fold(cb.selectCase<E, Int>(root.get(attribute))) { case, value -> case.`when`(value, value.ordinal) }
            .otherwise(values.size)
}
