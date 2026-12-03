package com.synder.cruise.tenancy

import java.time.Duration
import java.util.Collections
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test

/**
 * A background pass over the organizations side by side: one organization's slow pass holds up neither another
 * organization's pass in the same round nor its next round, while each organization's own projects still go one by one.
 */
class OrganizationPassesTest {
    private val acme = UUID.randomUUID()
    private val acmeWeb = Tenant(acme, UUID.randomUUID(), "acme-web")
    private val acmeApi = Tenant(acme, UUID.randomUUID(), "acme-api")
    private val globexApp = Tenant(UUID.randomUUID(), UUID.randomUUID(), "globex-app")
    private val initechApp = Tenant(UUID.randomUUID(), UUID.randomUUID(), "initech-app")

    /** The live projects, oldest first, as the database lists them now. */
    @Volatile private var live = listOf(acmeWeb, acmeApi, globexApp)

    private val passes = OrganizationPasses("review-monitor", Tenancy({ live }, { null }), 2)

    /** Every project's turn, as the tenant it ran as, in the order they ran. */
    private val turns: MutableList<Tenant?> = Collections.synchronizedList(mutableListOf())

    /** The projects whose turn waits until the test lets it go, with the latch it waits on, and the one that says it began. */
    private val held = ConcurrentHashMap<Tenant, CountDownLatch>()
    private val began = ConcurrentHashMap<Tenant, CountDownLatch>()

    private val turn: (Tenant) -> Unit = { tenant ->
        turns += TenantContext.get()
        began[tenant]?.countDown()
        held[tenant]?.await(10, TimeUnit.SECONDS)
    }

    /** [tenant]'s turn waits until the latch this answers is let go. */
    private fun slow(tenant: Tenant): CountDownLatch {
        began[tenant] = CountDownLatch(1)
        return CountDownLatch(1).also { held[tenant] = it }
    }

    private fun hasBegun(
        tenant: Tenant,
        within: Long = 5_000,
    ): Boolean = began.getValue(tenant).await(within, TimeUnit.MILLISECONDS)

    private fun turnsOf(tenant: Tenant) = turns.count { it == tenant }

    @AfterEach
    fun stop() {
        held.values.forEach { it.countDown() }
        passes.shutDown()
    }

    @Test
    fun `one organization's slow pass holds up no other organization's`() {
        val release = slow(acmeWeb)

        passes.runRound(turn)
        assertThat(hasBegun(acmeWeb)).isTrue()

        assertThat(eventually { turnsOf(globexApp) == 1 }).describedAs("globex is checked while acme's GitHub is slow").isTrue()
        assertThat(turns).doesNotContain(acmeApi)
        release.countDown()
        assertThat(passes.awaitIdle(Duration.ofSeconds(5))).isTrue()
        assertThat(turns).containsExactlyInAnyOrder(acmeWeb, acmeApi, globexApp)
    }

    @Test
    fun `an organization whose pass is still under way is left to it, and the others are checked as often as before`() {
        val release = slow(acmeWeb)
        passes.runRound(turn)
        assertThat(hasBegun(acmeWeb)).isTrue()

        // The rounds after it, acme's first pass still waiting on its GitHub: globex is checked again, acme is not started twice.
        assertThat(eventually { passes.runRound(turn).let { turnsOf(globexApp) >= 3 } }).isTrue()
        assertThat(turnsOf(acmeWeb)).isEqualTo(1)

        release.countDown()
        assertThat(passes.awaitIdle(Duration.ofSeconds(5))).isTrue()
        passes.runRound(turn)
        assertThat(passes.awaitIdle(Duration.ofSeconds(5))).isTrue()
        assertThat(turnsOf(acmeWeb)).describedAs("its pass over, acme is checked again").isEqualTo(2)
    }

    @Test
    fun `an organization's projects go one after another, oldest first, each as its project`() {
        passes.runRound(turn)

        assertThat(passes.awaitIdle(Duration.ofSeconds(5))).isTrue()
        assertThat(turns.filter { it?.orgId == acme }).containsExactly(acmeWeb, acmeApi)
    }

    @Test
    fun `no more organizations than the pool's threads are checked at once`() {
        live = listOf(acmeWeb, globexApp, initechApp)
        val releases = live.map(::slow)
        val atOnce = AtomicInteger()
        val most = AtomicInteger()
        val counted: (Tenant) -> Unit = { tenant ->
            most.accumulateAndGet(atOnce.incrementAndGet(), ::maxOf)
            try {
                turn(tenant)
            } finally {
                atOnce.decrementAndGet()
            }
        }

        passes.runRound(counted)
        assertThat(hasBegun(acmeWeb)).isTrue()
        assertThat(hasBegun(globexApp)).isTrue()
        assertThat(hasBegun(initechApp, within = 300)).describedAs("the third waits for a thread").isFalse()

        releases.forEach { it.countDown() }
        assertThat(passes.awaitIdle(Duration.ofSeconds(5))).isTrue()
        assertThat(most.get()).isEqualTo(2)
        assertThat(turns).containsExactlyInAnyOrder(acmeWeb, globexApp, initechApp)
    }

    @Test
    fun `a failing project does not stop its organization's next, and one archived since the round began is skipped`() {
        val acmeDocs = Tenant(acme, UUID.randomUUID(), "acme-docs")
        live = listOf(acmeWeb, acmeApi, acmeDocs)
        val step: (Tenant) -> Unit = { tenant ->
            turn(tenant)
            when (tenant) {
                acmeWeb -> error("GitHub answered 502")
                acmeApi -> live = live - acmeDocs
                else -> {}
            }
        }

        passes.runRound(step)

        assertThat(passes.awaitIdle(Duration.ofSeconds(5))).isTrue()
        assertThat(turns).containsExactly(acmeWeb, acmeApi)
    }

    /** Whether [condition] holds within five seconds. */
    private fun eventually(condition: () -> Boolean): Boolean {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (System.nanoTime() < deadline) {
            if (condition()) return true
            Thread.sleep(10)
        }
        return false
    }
}
