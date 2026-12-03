package com.synder.cruise.configuration

import com.synder.cruise.tenancy.TenantTaskDecoratorConfig
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.core.task.TaskDecorator
import org.springframework.core.task.TaskRejectedException
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor

/** `@Async` work runs on a bounded pool of named threads, and work the full pool cannot take is refused, not piled up. */
class AsyncWorkPoolTest {
    private val asIs = TaskDecorator { it }

    @Test
    fun `the portal's async work runs on at most 16 named threads, with 200 tasks waiting at most`() {
        val configurer = TenantTaskDecoratorConfig()
        try {
            val pool = configurer.asyncExecutor as ThreadPoolTaskExecutor
            val thread = CountDownLatch(1)
            var name = ""
            pool.execute {
                name = Thread.currentThread().name
                thread.countDown()
            }

            assertThat(thread.await(5, TimeUnit.SECONDS)).isTrue()
            assertThat(name).startsWith("async-")
            assertThat(pool.corePoolSize).isEqualTo(16)
            assertThat(pool.maxPoolSize).isEqualTo(16)
            assertThat(pool.queueCapacity).isEqualTo(200)
            assertThat(pool.threadPoolExecutor.allowsCoreThreadTimeOut()).describedAs("idle threads are let go").isTrue()
        } finally {
            configurer.destroy()
        }
    }

    /** Every thread busy and every place in the queue taken: the next task is refused at once and never runs. */
    @Test
    fun `work the full pool cannot take is refused, and runs neither later nor on the caller's thread`() {
        val pool = AsyncWorkPool.create(asIs, threads = 1, queueCapacity = 1)
        val release = CountDownLatch(1)
        val busy = CountDownLatch(1)
        val ran = AtomicInteger()
        try {
            pool.execute {
                busy.countDown()
                release.await(10, TimeUnit.SECONDS)
                ran.incrementAndGet()
            }
            assertThat(busy.await(5, TimeUnit.SECONDS)).isTrue()
            pool.execute { ran.incrementAndGet() }

            assertThatThrownBy { pool.execute { ran.addAndGet(100) } }.isInstanceOf(TaskRejectedException::class.java)

            release.countDown()
            pool.threadPoolExecutor.shutdown()
            assertThat(pool.threadPoolExecutor.awaitTermination(5, TimeUnit.SECONDS)).isTrue()
            assertThat(ran.get()).describedAs("the running and the waiting task ran, the refused one did not").isEqualTo(2)
        } finally {
            release.countDown()
            pool.shutdown()
        }
    }

    /** As many threads as there is work, up to the limit, before anything waits: no task waits while a thread could start. */
    @Test
    fun `the pool grows before anything waits`() {
        val pool = AsyncWorkPool.create(asIs, threads = 3, queueCapacity = 10)
        val release = CountDownLatch(1)
        val running = CountDownLatch(3)
        try {
            repeat(3) {
                pool.execute {
                    running.countDown()
                    release.await(10, TimeUnit.SECONDS)
                }
            }

            assertThat(running.await(5, TimeUnit.SECONDS)).describedAs("three tasks run at once on three threads").isTrue()
            assertThat(pool.threadPoolExecutor.queue).isEmpty()
        } finally {
            release.countDown()
            pool.shutdown()
        }
    }
}
