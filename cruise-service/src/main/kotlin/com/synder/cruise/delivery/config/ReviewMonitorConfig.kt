package com.synder.cruise.delivery.config

import com.synder.cruise.delivery.config.jobs.ReviewMonitorJob
import com.synder.cruise.tenancy.OrganizationPasses
import com.synder.cruise.tenancy.Tenancy
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

/**
 * The review monitor's organizations, checked side by side ([ReviewMonitorJob]): at most [PARALLELISM] at once, on threads
 * named `review-monitor-N`. A pass reads GitHub and the database and holds no transaction across a call, so a few at once
 * share the database's connections with the requests and the other jobs; one organization's slow GitHub holds one of them.
 */
@Configuration(proxyBeanMethods = false)
class ReviewMonitorConfig {
    @Bean(destroyMethod = "shutDown")
    fun reviewMonitorPasses(tenancy: Tenancy): OrganizationPasses = OrganizationPasses("review-monitor", tenancy, PARALLELISM)

    companion object {
        /** How many organizations the review monitor checks at once. */
        const val PARALLELISM = 4
    }
}
