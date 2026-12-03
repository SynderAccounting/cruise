package com.synder.cruise.tenancy

import com.synder.cruise.configuration.AccessLossWorkPool
import com.synder.cruise.configuration.AsyncWorkPool
import java.util.concurrent.Executor
import org.springframework.beans.factory.DisposableBean
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.task.TaskDecorator
import org.springframework.scheduling.annotation.AsyncConfigurer
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor

/**
 * Work handed to Spring's `@Async` — the Slack modal's submission — runs as the tenant that handed it over. What applies
 * the decorator is this [AsyncConfigurer]: `@EnableAsync` runs every `@Async` method on the executor it gives. A
 * `TaskDecorator` bean would decorate nothing here: Boot hands one only to its own `applicationTaskExecutor`, which it
 * never builds in this portal, because the WebSocket broker's executors make it back off — `@Async` then fell back to a
 * plain executor that carried no tenant.
 *
 * The work of a lost access runs on a pool of its own that never refuses any ([accessLossWorkPool]), decorated the same way.
 */
@Configuration(proxyBeanMethods = false)
class TenantTaskDecoratorConfig :
    AsyncConfigurer,
    DisposableBean {
    /** Carries the tenant of the thread that hands work over into the thread that runs it ([TenantContext.wrap]). */
    fun tenantTaskDecorator(): TaskDecorator = TaskDecorator { work -> TenantContext.wrap(work) }

    /** Started on first use: a configurer made only for its decorator starts no threads. */
    private val executor: Lazy<ThreadPoolTaskExecutor> = lazy { AsyncWorkPool.create(tenantTaskDecorator()) }

    /**
     * The bounded pool of [AsyncWorkPool], with the tenant carried over. Not a bean of its own: the configurer is how
     * `@EnableAsync` finds it, and [destroy] stops it. The uncaught-exception handler stays Spring's default.
     */
    override fun getAsyncExecutor(): Executor = executor.value

    /**
     * The pool of [AccessLossWorkPool], with the tenant carried over as on the shared one. A bean named for `@Async` to find
     * it by: Spring starts it, and stops it with the portal.
     */
    @Bean(AccessLossWorkPool.NAME)
    fun accessLossWorkPool(): ThreadPoolTaskExecutor = AccessLossWorkPool.create(tenantTaskDecorator())

    /** Lets the work under way and waiting finish, for a while ([AsyncWorkPool.AWAIT_TERMINATION_SECONDS]), when the portal stops. */
    override fun destroy() {
        if (executor.isInitialized()) executor.value.shutdown()
    }
}
