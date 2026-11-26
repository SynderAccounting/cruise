package com.synder.cruise.configuration

import org.springframework.context.annotation.Configuration
import org.springframework.web.servlet.config.annotation.CorsRegistry
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer

@Configuration
class WebConfig(
    private val corsOrigins: CorsOrigins,
) : WebMvcConfigurer {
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
