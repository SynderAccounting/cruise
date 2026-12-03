package com.synder.cruise.tenancy

import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.transaction.support.TransactionSynchronizationManager

class TenantContextTest {
    private val a = Tenant(UUID.randomUUID(), UUID.randomUUID(), "a")
    private val b = Tenant(UUID.randomUUID(), UUID.randomUUID(), "b")

    private val warnings = CopyOnWriteArrayList<String>()
    private val logReport = TenantContext.warn

    @BeforeEach
    fun observeReports() {
        TenantContext.warn = { warnings += it }
    }

    @AfterEach
    fun restoreReports() {
        TenantContext.warn = logReport
    }

    /** This class's reports only: another test of this JVM may report from a thread of its own meanwhile. */
    private fun reported() = warnings.filter { "TenantContextTest" in it }

    /** [block] with a transaction open on this thread, as far as Spring can tell — what a `@Transactional` method runs in. */
    private inline fun <T> inTransaction(block: () -> T): T {
        TransactionSynchronizationManager.setActualTransactionActive(true)
        try {
            return block()
        } finally {
            TransactionSynchronizationManager.setActualTransactionActive(false)
        }
    }

    private fun fromTheQueue() = TenantContext.run(a) { TenantContext.get() }

    private fun fromTheJanitor() = TestTenancy.single().asPlatform { TenantContext.get() }

    /**
     * Hibernate fixes a session's tenant when the session opens: one set inside an open transaction changes nothing for its
     * statements. The block still runs as the tenant asked for, and the thread gets its own back — the report only logs.
     */
    @Test
    fun `a tenant set inside an open transaction is reported once per caller, and the block still runs as it`() {
        val seen = inTransaction { List(2) { fromTheQueue() } + fromTheJanitor() }

        assertThat(seen).containsExactly(a, a, Tenant.PLATFORM)
        assertThat(TenantContext.get()).isNull()
        assertThat(reported()).hasSize(2)
        assertThat(reported()[0]).isEqualTo(
            "Tenant changed inside an open transaction (from no tenant to project ${a.projectId}), " +
                "from TenantContextTest.fromTheQueue <- TenantContextTest.a tenant set inside an open transaction is reported once per " +
                "caller, and the block still runs as it — " +
                "Hibernate keeps the tenant the session opened with: set the tenant before the transaction starts",
        )
        assertThat(reported()[1])
            .describedAs("Tenancy is the machinery: the report names who asked it for the platform")
            .startsWith("Tenant changed inside an open transaction (from no tenant to the platform), from TenantContextTest.fromTheJanitor <- ")
    }

    @Test
    fun `a tenant set with no transaction open is not reported`() {
        TenantContext.run(a) { TenantContext.run(b) { TenantContext.run(null) { TenantContext.get() } } }

        assertThat(reported()).isEmpty()
    }

    /** The tenant set before the transaction starts, as it should be, and set again inside it: nothing changes. */
    @Test
    fun `the same tenant set again inside an open transaction is not reported`() {
        TenantContext.run(a) { inTransaction { TenantContext.run(a) { TenantContext.get() } } }

        assertThat(reported()).isEmpty()
    }

    @Test
    fun `a block runs as its tenant and the thread gets its own back`() {
        assertThat(TenantContext.get()).isNull()

        val seen = TenantContext.run(a) { TenantContext.run(b) { TenantContext.get() } to TenantContext.get() }

        assertThat(seen).isEqualTo(b to a)
        assertThat(TenantContext.get()).isNull()
    }

    @Test
    fun `a failing block still puts the tenant back`() {
        assertThatThrownBy { TenantContext.run(a) { error("boom") } }.hasMessage("boom")

        assertThat(TenantContext.get()).isNull()
    }

    @Test
    fun `running as no tenant hides the outer one`() {
        val seen = TenantContext.run(a) { TenantContext.run(null) { TenantContext.get() } }

        assertThat(seen).isNull()
    }

    @Test
    fun `wrapped work runs on another thread as the tenant that handed it over`() {
        val seen = AtomicReference<Tenant?>()
        val work = TenantContext.run(a) { TenantContext.wrap { seen.set(TenantContext.get()) } }

        Thread(work).apply {
            start()
            join()
        }

        assertThat(seen.get()).isEqualTo(a)
    }

    @Test
    fun `running as nobody sets no tenant, and the thread gets its own back`() {
        val seen = TenantContext.run(a) { TenantContext.runAsNobody { TenantContext.get() to TenantContext.isNobody() } }

        assertThat(seen).isEqualTo(null to true)
        assertThat(TenantContext.get()).isNull()
        assertThat(TenantContext.isNobody()).isFalse()
    }

    /**
     * A cached read's scope tells nobody from no tenant set: the two must never share one, which folding them into the
     * same "-" would do.
     */
    @Test
    fun `cacheScope is distinct for nobody, no tenant set, and a tenant`() {
        assertThat(TenantContext.cacheScope()).isEqualTo("-")
        assertThat(TenantContext.runAsNobody { TenantContext.cacheScope() }).isEqualTo("nobody")
        assertThat(TenantContext.cacheScope()).describedAs("nobody's mark is gone once the block ends").isEqualTo("-")
        assertThat(TenantContext.run(a) { TenantContext.cacheScope() }).isEqualTo("${a.orgId}/${a.projectId}")
    }

    /** A tenant set explicitly inside nobody — the platform's own read, a project's turn — is that tenant, and nobody comes back after it. */
    @Test
    fun `a tenant set inside nobody is that tenant, and nobody comes back after it`() {
        val seen =
            TenantContext.runAsNobody {
                val inner = TenantContext.run(a) { TenantContext.get() to TenantContext.isNobody() }
                val none = TenantContext.run(null) { TenantContext.isNobody() }
                Triple(inner, none, TenantContext.isNobody())
            }

        assertThat(seen).isEqualTo(Triple(a to false, false, true))
        assertThat(TenantContext.isNobody()).isFalse()
    }

    @Test
    fun `a failing block still puts nobody back`() {
        assertThatThrownBy { TenantContext.runAsNobody { error("boom") } }.hasMessage("boom")

        assertThat(TenantContext.isNobody()).isFalse()
    }

    @Test
    fun `wrapped work runs on another thread as nobody when nobody handed it over`() {
        val seen = AtomicReference<Pair<Tenant?, Boolean>>()
        val work = TenantContext.runAsNobody { TenantContext.wrap { seen.set(TenantContext.get() to TenantContext.isNobody()) } }

        Thread(work).apply {
            start()
            join()
        }

        assertThat(seen.get()).isEqualTo(null to true)
    }

    /**
     * What a hand-off carries: the tenant, or nobody — never "no tenant set" in nobody's place,
     * which tenancy's reports name as a path to give a tenant.
     */
    @Test
    fun `a snapshot runs work elsewhere as the tenant, as nobody, or as neither, whichever the thread ran as`() {
        val captured =
            listOf(
                TenantContext.run(a) { TenantContext.snapshot() },
                TenantContext.runAsNobody { TenantContext.snapshot() },
                TenantContext.run(null) { TenantContext.snapshot() },
            )
        val seen = AtomicReference<List<Pair<Tenant?, Boolean>>>()

        Thread {
            seen.set(TenantContext.run(b) { captured.map { TenantContext.runAs(it) { TenantContext.get() to TenantContext.isNobody() } } })
        }.apply {
            start()
            join()
        }

        assertThat(captured).containsExactly(TenantSnapshot(a, false), TenantSnapshot(null, true), TenantSnapshot(null, false))
        assertThat(seen.get()).containsExactly(a to false, null to true, null to false)
    }

    @Test
    fun `running as a snapshot puts back what the thread ran as, even when the work fails`() {
        val nobody = TenantContext.runAsNobody { TenantContext.snapshot() }

        val after =
            TenantContext.run(b) {
                runCatching { TenantContext.runAs(nobody) { error("boom") } }
                TenantContext.get() to TenantContext.isNobody()
            }

        assertThat(after).isEqualTo(b to false)
        assertThat(TenantContext.isNobody()).isFalse()
    }

    @Test
    fun `the seed tenant is the seed organization with its project in a directory of its own`() {
        assertThat(TestTenancy.SEED.orgId).isEqualTo(UUID.fromString("00000000-0000-4000-8000-00000000c10b"))
        assertThat(TestTenancy.SEED.projectId).isEqualTo(UUID.fromString("00000000-0000-4000-8000-0000000005d0"))
        assertThat(TestTenancy.SEED.storageKey).isEqualTo("seed-seed")
        assertThat(Tenant.PLATFORM.isPlatform).isTrue()
        assertThat(TestTenancy.SEED.isPlatform).isFalse()
    }
}
