package com.synder.cruise.configuration

import io.swagger.v3.oas.models.Components
import io.swagger.v3.oas.models.OpenAPI
import io.swagger.v3.oas.models.info.Info
import io.swagger.v3.oas.models.security.SecurityRequirement
import io.swagger.v3.oas.models.security.SecurityScheme
import io.swagger.v3.oas.models.servers.Server
import org.springframework.boot.info.BuildProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

/**
 * The API's description at `/v3/api-docs`, and Swagger UI over it, for people signed in to the portal
 * ([com.synder.cruise.security.SecurityConfiguration] lets nobody else read them). It names the portal's own
 * version, and a relative server: behind nginx the address the backend sees is not the one callers use, so "this
 * portal" is the only server it can name truthfully.
 */
@Configuration
class OpenApiConfig(
    /** Nullable: `bootRun` and the test context have no build-info.properties, only the real jar does. */
    private val buildProperties: BuildProperties?,
) {
    @Bean
    fun openApi(): OpenAPI =
        OpenAPI()
            .info(
                Info()
                    .title("Cruise Portal API")
                    .description("API for AI flow management")
                    .version(buildProperties?.version ?: "dev"),
            ).servers(listOf(Server().url("/").description("This portal")))
            .addSecurityItem(SecurityRequirement().addList("bearer-jwt"))
            .components(
                Components().addSecuritySchemes(
                    "bearer-jwt",
                    SecurityScheme()
                        .type(SecurityScheme.Type.HTTP)
                        .scheme("bearer")
                        .bearerFormat("JWT"),
                ),
            )
}
