package com.synder.cruise

import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantContext
import com.synder.cruise.tenancy.TenantTaskDecoratorConfig
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.scheduling.annotation.AsyncConfigurer
import org.springframework.test.context.ActiveProfiles

@SpringBootTest
@ActiveProfiles("test")
@Tag("integration")
class CruisePortalApplicationTests {
    @Autowired lateinit var asyncConfigurers: List<AsyncConfigurer>

    @Test
    fun contextLoads() {
    }

    /**
     * `@EnableAsync` runs `@Async` work on the executor of the one [AsyncConfigurer] there is. Without the portal's, Spring
     * falls back to a plain executor — Boot builds none of its own here — and the work loses the caller's project.
     */
    @Test
    fun `async work runs on the portal's executor, as the project that handed it over`() {
        val configurer = asyncConfigurers.single()
        val acme = Tenant(UUID.randomUUID(), UUID.randomUUID(), "acme")
        val seen = CompletableFuture<Tenant?>()

        TenantContext.run(acme) { configurer.asyncExecutor!!.execute { seen.complete(TenantContext.get()) } }

        assertThat(configurer).isInstanceOf(TenantTaskDecoratorConfig::class.java)
        assertThat(seen.get(5, TimeUnit.SECONDS)).isEqualTo(acme)
    }
}
