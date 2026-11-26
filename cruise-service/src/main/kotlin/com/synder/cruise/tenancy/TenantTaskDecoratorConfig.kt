package com.synder.cruise.tenancy

import java.util.concurrent.Executor
import org.springframework.context.annotation.Configuration
import org.springframework.core.task.SimpleAsyncTaskExecutor
import org.springframework.core.task.TaskDecorator
import org.springframework.scheduling.annotation.AsyncConfigurer

/**
 * Work handed to Spring's `@Async` — the Slack modal's submission — runs as the tenant that handed it over. What applies
 * the decorator is this [AsyncConfigurer]: `@EnableAsync` runs every `@Async` method on the executor it gives. A
 * `TaskDecorator` bean would decorate nothing here: Boot hands one only to its own `applicationTaskExecutor`, which it
 * never builds in this portal, because the WebSocket broker's executors make it back off — `@Async` then fell back to a
 * plain executor that carried no tenant.
 */
@Configuration(proxyBeanMethods = false)
class TenantTaskDecoratorConfig : AsyncConfigurer {
    /** Carries the tenant of the thread that hands work over into the thread that runs it ([TenantContext.wrap]). */
    fun tenantTaskDecorator(): TaskDecorator = TaskDecorator { work -> TenantContext.wrap(work) }

    /**
     * The executor Spring fell back to before: a new `SimpleAsyncTaskExecutor-N` thread per call — now with the tenant
     * carried over. The uncaught-exception handler stays Spring's default.
     */
    override fun getAsyncExecutor(): Executor = SimpleAsyncTaskExecutor().apply { setTaskDecorator(tenantTaskDecorator()) }
}
