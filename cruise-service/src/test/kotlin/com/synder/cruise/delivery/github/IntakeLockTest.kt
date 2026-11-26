package com.synder.cruise.delivery.github

import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantContext
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** One intake at a time per project (ACME-1460): the webhook's try gives up while another intake holds the project. */
class IntakeLockTest {
    private val lock = IntakeLock()
    private val web = Tenant(UUID.randomUUID(), UUID.randomUUID())
    private val api = Tenant(web.orgId, UUID.randomUUID())

    @Test
    fun `a try runs when the project is free, and gives up while another intake holds it`() {
        val held = CountDownLatch(1)
        val release = CountDownLatch(1)
        val holder =
            thread {
                TenantContext.run(web) {
                    lock.forProject {
                        held.countDown()
                        release.await(5, TimeUnit.SECONDS)
                    }
                }
            }
        held.await(5, TimeUnit.SECONDS)

        var ran = 0
        assertThat(TenantContext.run(web) { lock.tryForProject { ran++ } }).isFalse()
        assertThat(TenantContext.run(api) { lock.tryForProject { ran++ } }).describedAs("another project is free").isTrue()

        release.countDown()
        holder.join(5_000)
        assertThat(TenantContext.run(web) { lock.tryForProject { ran++ } }).isTrue()
        assertThat(ran).isEqualTo(2)
    }
}
