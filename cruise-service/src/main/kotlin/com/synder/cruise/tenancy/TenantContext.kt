package com.synder.cruise.tenancy

import mu.KotlinLogging
import org.springframework.transaction.support.TransactionSynchronizationManager

private val logger = KotlinLogging.logger {}

/**
 * The tenant the current thread works for. Set around a request by the security filters, around an agent's call, around
 * each project's turn of a background pass, and carried into the threads work is handed to ([wrap], [snapshot]). Never set and left:
 * [run] puts back what was there, so a pooled thread cannot carry one request's tenant into the next.
 *
 * Hibernate fixes a session's tenant when the session opens, so a tenant set inside an open transaction changes nothing
 * for that transaction's statements. [run] reports such a change where it is made, once per calling chain
 * ([OncePerCaller]): [TenantSessionGuard] sees it only in a statement prepared while the changed tenant is still set, and
 * misses an insert flushed at commit, after the tenant was put back. It only reports; the block runs as asked.
 *
 * Nobody ([runAsNobody]) is no tenant, as "no tenant set" is — reads of a project's data see nothing and inserts fail —
 * but on purpose: the request of a signed-in person in no organization, or a platform admin's request. It is a choice,
 * not a path someone forgot to give a tenant, so tenancy's reports stay quiet about it.
 */
object TenantContext {
    @PublishedApi
    internal val current = ThreadLocal<Tenant?>()

    /** Set while [runAsNobody] runs, and cleared inside any [run] it holds: a tenant set explicitly is that tenant. */
    @PublishedApi
    internal val nobody = ThreadLocal<Boolean>()

    /** Where a tenant changed inside an open transaction is reported: the log. A test swaps in its own function and puts this one back. */
    @Volatile
    internal var warn: (String) -> Unit = { message -> logger.warn { message } }

    private val reports = OncePerCaller(warn = { message -> warn(message) })

    private const val CHANGED_IN_TRANSACTION = "tenant changed in an open transaction"

    /** The tenant set on this thread, or null when none is — and while this thread runs as nobody ([isNobody]). */
    fun get(): Tenant? = current.get()

    /** Whether this thread runs as nobody ([runAsNobody]): no tenant, by choice. */
    fun isNobody(): Boolean = nobody.get() == true

    /**
     * What a cache of data read through the open project's connections files it under: the project — the organization when
     * none is open, "nobody" while this thread runs as nobody, "-" with no tenant set. Distinct from "-": nobody and "no
     * tenant set" never share a cached read.
     */
    fun cacheScope(): String = get()?.let { "${it.orgId}/${it.projectId}" } ?: if (isNobody()) "nobody" else "-"

    /** Runs [block] as [tenant] (as none for null), then puts back whatever this thread ran as before. */
    inline fun <T> run(
        tenant: Tenant?,
        block: () -> T,
    ): T = within(tenant, asNobody = false, block)

    /**
     * Runs [block] as nobody: no tenant, by choice — reads of a project's data see nothing and inserts fail, and tenancy's
     * reports stay quiet. Then puts back whatever this thread ran as before.
     */
    inline fun <T> runAsNobody(block: () -> T): T = within(null, asNobody = true, block)

    /**
     * What this thread runs as now — its tenant, or nobody — for work that runs later or elsewhere as the same ([runAs]): a
     * reader thread a session outlives its request with, a commit's callback, a parallel stream.
     */
    fun snapshot(): TenantSnapshot = TenantSnapshot(get(), isNobody())

    /** Runs [block] as [snapshot] — its tenant, or as nobody — then puts back whatever this thread ran as before. */
    inline fun <T> runAs(
        snapshot: TenantSnapshot,
        block: () -> T,
    ): T = within(snapshot.tenant, snapshot.nobody, block)

    /** [work] that runs, on whatever thread takes it, as the tenant this thread runs as now — or as nobody, as it does now. */
    fun wrap(work: Runnable): Runnable {
        val captured = snapshot()
        return Runnable { runAs(captured) { work.run() } }
    }

    /** [run] and [runAsNobody]: [block] as [tenant], as nobody when [asNobody], then the thread's own state back. */
    @PublishedApi
    internal inline fun <T> within(
        tenant: Tenant?,
        asNobody: Boolean,
        block: () -> T,
    ): T {
        val previous = current.get()
        val wasNobody = nobody.get()
        reportChangeInTransaction(previous, tenant)
        if (tenant == null) current.remove() else current.set(tenant)
        if (asNobody) nobody.set(true) else nobody.remove()
        try {
            return block()
        } finally {
            if (previous == null) current.remove() else current.set(previous)
            if (wasNobody == null) nobody.remove() else nobody.set(wasNobody)
        }
    }

    /**
     * Reports [run] setting [to] in place of [from] while a transaction is open on this thread: its session keeps [from].
     * Out of line, so the check is not copied into every caller [run] is inlined into.
     */
    @PublishedApi
    internal fun reportChangeInTransaction(
        from: Tenant?,
        to: Tenant?,
    ) {
        if (from == to || !TransactionSynchronizationManager.isActualTransactionActive()) return
        reports.report(CHANGED_IN_TRANSACTION) { chain ->
            "Tenant changed inside an open transaction (from ${Tenant.describe(from)} to ${Tenant.describe(to)}), from $chain — " +
                "Hibernate keeps the tenant the session opened with: set the tenant before the transaction starts"
        }
    }
}
