package com.synder.cruise.delivery.config

import org.springframework.beans.factory.config.AutowireCapableBeanFactory
import org.springframework.boot.quartz.autoconfigure.SchedulerFactoryBeanCustomizer
import org.springframework.context.ApplicationContext
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

/**
 * Quartz DI wiring.
 *
 * Spring Boot's Quartz autoconfiguration provides a [org.quartz.Scheduler] bean backed by the
 * default RAM job store. By default Quartz instantiates [org.quartz.Job]s reflectively, which
 * leaves our constructor-injected `@Component` jobs with null dependencies. The
 * [AutowiringSpringBeanJobFactory] below runs each freshly-created job through the Spring
 * [AutowireCapableBeanFactory] so its dependencies are populated before `execute` is called.
 */
@Configuration
class QuartzConfig {
    /**
     * Installs the autowiring job factory on the Boot-managed `SchedulerFactoryBean`.
     */
    @Bean
    fun schedulerJobFactoryCustomizer(applicationContext: ApplicationContext): SchedulerFactoryBeanCustomizer =
        SchedulerFactoryBeanCustomizer { factoryBean ->
            val jobFactory = AutowiringSpringBeanJobFactory()
            jobFactory.setApplicationContext(applicationContext)
            factoryBean.setJobFactory(jobFactory)
        }
}
