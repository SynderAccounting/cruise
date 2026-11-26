package com.synder.cruise.tenancy

import java.util.concurrent.ConcurrentHashMap
import java.util.stream.Collectors

/**
 * How tenancy's runtime checks ([MissingTenantInspector], [TenantSessionGuard], [TenantContext]'s tenant changed inside a
 * transaction, the settings lookup's read with no tenant) report: once per finding and calling chain, so a path that runs
 * a thousand times logs one line. The chain is the first three frames of the portal's own code outside the tenancy
 * package, innermost first — `TaskLog.append <- DeliveryService.startPhase <- DeliveryController.start` — which is enough
 * to see the entry point that needs a tenant.
 * The tenancy package is the machinery (the checks themselves, [Tenancy]'s wrappers), not a path to wrap, so its frames
 * are skipped; its tests count as callers, since they stand in for the portal's code. A check that lives elsewhere names
 * its own machinery in [machinery] — classes whose frames are skipped the same way, their tests still counting. Both a
 * finding and a chain come from a fixed set, so what is remembered stays bounded.
 */
internal class OncePerCaller(
    private val warn: (String) -> Unit,
    private val machinery: Set<String> = emptySet(),
) {
    private val reported = ConcurrentHashMap.newKeySet<String>()

    /** Reports the message [describe] builds from the calling chain, unless [finding] was reported from that chain already. */
    fun report(
        finding: String,
        describe: (chain: String) -> String,
    ) {
        val chain = callerChain(machinery)
        if (reported.add("$finding@$chain")) warn(describe(chain))
    }

    companion object {
        private const val APP = "com.synder.cruise."
        private const val TENANCY = "com.synder.cruise.tenancy."
        private const val DEPTH = 3L
        private val walker: StackWalker = StackWalker.getInstance()

        /**
         * The current thread's calling chain, skipping the frames of [machinery] as well as tenancy's own; "outside the
         * portal's code" when no frame of it is the portal's.
         */
        fun callerChain(machinery: Set<String> = emptySet()): String =
            walker
                .walk { frames ->
                    frames
                        .filter { isCaller(it.className, machinery) }
                        .limit(DEPTH)
                        .map { "${it.className.substringAfterLast('.')}.${it.methodName}" }
                        .collect(Collectors.toList())
                }.joinToString(" <- ")
                .ifEmpty { "outside the portal's code" }

        /**
         * The portal's own code: not a Spring proxy (`$$`), not one of [machinery]'s classes (their lambdas and inner
         * classes included), and not the tenancy machinery unless it is a test of it.
         */
        private fun isCaller(
            className: String,
            machinery: Set<String>,
        ): Boolean =
            className.startsWith(APP) &&
                "$$" !in className &&
                className.substringBefore('$') !in machinery &&
                (!className.startsWith(TENANCY) || className.substringBefore('$').endsWith("Test"))
    }
}
