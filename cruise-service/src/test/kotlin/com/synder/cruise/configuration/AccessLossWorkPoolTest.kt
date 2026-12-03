package com.synder.cruise.configuration

import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantContext
import com.synder.cruise.tenancy.TenantTaskDecoratorConfig
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor

/** The work of a lost access runs on a small pool of its own, as the tenant that handed it over, and is never refused. */
class AccessLossWorkPoolTest {
    /** The pool as the portal builds it, started as Spring starts a bean. */
    private fun pool(): ThreadPoolTaskExecutor = TenantTaskDecoratorConfig().accessLossWorkPool().apply { initialize() }

    @Test
    fun `access-loss work runs on its own named threads, as the tenant that handed it over`() {
        val pool = pool()
        val acme = Tenant(UUID.randomUUID(), UUID.randomUUID(), "acme")
        val seen = CompletableFuture<Pair<Tenant?, String>>()
        try {
            TenantContext.run(acme) { pool.execute { seen.complete(TenantContext.get() to Thread.currentThread().name) } }

            val (tenant, thread) = seen.get(5, TimeUnit.SECONDS)
            assertThat(tenant).isEqualTo(acme)
            assertThat(thread).startsWith("access-loss-")
            assertThat(pool.maxPoolSize).isEqualTo(2)
        } finally {
            pool.shutdown()
        }
    }

    /** Both threads busy: however much work comes meanwhile, all of it waits its turn and runs. */
    @Test
    fun `work that finds every thread busy waits its turn, however much of it there is`() {
        val pool = pool()
        val release = CountDownLatch(1)
        val busy = CountDownLatch(AccessLossWorkPool.THREADS)
        val ran = CountDownLatch(WAITING)
        try {
            repeat(AccessLossWorkPool.THREADS) {
                pool.execute {
                    busy.countDown()
                    release.await(10, TimeUnit.SECONDS)
                }
            }
            assertThat(busy.await(5, TimeUnit.SECONDS)).isTrue()

            repeat(WAITING) { pool.execute { ran.countDown() } }
            release.countDown()

            assertThat(ran.await(5, TimeUnit.SECONDS)).describedAs("none of the waiting work was refused").isTrue()
        } finally {
            release.countDown()
            pool.shutdown()
        }
    }

    private companion object {
        /** More work than the shared pool's queue holds. */
        const val WAITING = 1_000
    }
}
