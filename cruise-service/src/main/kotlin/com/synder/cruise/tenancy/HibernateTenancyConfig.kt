package com.synder.cruise.tenancy

import org.hibernate.cfg.AvailableSettings
import org.springframework.boot.hibernate.autoconfigure.HibernatePropertiesCustomizer
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

/**
 * Hibernate's side of tenancy: whose project a session is for, the report of statements issued for nobody's, and the
 * report of statements issued for another tenant than the one their session opened with.
 */
@Configuration
class HibernateTenancyConfig {
    @Bean
    fun tenancyHibernateProperties(): HibernatePropertiesCustomizer =
        HibernatePropertiesCustomizer { properties ->
            properties[AvailableSettings.MULTI_TENANT_IDENTIFIER_RESOLVER] = ProjectTenantIdentifierResolver()
            properties[AvailableSettings.STATEMENT_INSPECTOR] = MissingTenantInspector()
            // A class name, not an instance: Hibernate builds a guard of its own for every session it opens.
            properties[AvailableSettings.AUTO_SESSION_EVENTS_LISTENER] = TenantSessionGuard::class.java.name
        }
}
