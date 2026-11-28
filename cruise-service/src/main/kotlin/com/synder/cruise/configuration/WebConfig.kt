package com.synder.cruise.configuration

import com.synder.cruise.security.DemoAccountInterceptor
import org.springframework.context.annotation.Configuration
import org.springframework.web.servlet.config.annotation.CorsRegistry
import org.springframework.web.servlet.config.annotation.InterceptorRegistry
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer

@Configuration
class WebConfig(
    private val corsOrigins: CorsOrigins,
    private val demoAccountInterceptor: DemoAccountInterceptor,
) : WebMvcConfigurer {
    /** A demo account's writes to what it may only look at are refused before any handler runs. */
    override fun addInterceptors(registry: InterceptorRegistry) {
        registry.addInterceptor(demoAccountInterceptor).addPathPatterns("/api/**")
    }

    override fun addCorsMappings(registry: CorsRegistry) {
        val origins = corsOrigins.list.toTypedArray()
        registry
            .addMapping("/api/**")
            .allowedOrigins(*origins)
            .allowedMethods("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS")
            .allowedHeaders("Content-Type", "Authorization", "Accept", "X-Requested-With", "X-Cruise-Project", "X-Cruise-Org")
            .allowCredentials(true)
            .maxAge(3600)
        registry
            .addMapping("/ws/**")
            .allowedOrigins(*origins)
            .allowedMethods("GET", "POST")
            .allowedHeaders("Content-Type", "Authorization", "Accept")
            .allowCredentials(true)
    }
}
