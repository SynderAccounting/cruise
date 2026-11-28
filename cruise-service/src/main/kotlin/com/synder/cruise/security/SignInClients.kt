package com.synder.cruise.security

import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository

/**
 * The application's ClientRegistrationRepository is [SignInProviders.registrations]: the services set up to sign in with,
 * possibly none. Spring Boot has no registrations of its own to make a repository of — nothing is set under
 * `spring.security.oauth2.client.registration` — and keeps the authorized clients of this one.
 */
@Configuration
class SignInClients {
    @Bean
    fun clientRegistrationRepository(providers: SignInProviders): ClientRegistrationRepository = providers.registrations
}
