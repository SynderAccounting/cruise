package com.synder.cruise.security

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.boot.autoconfigure.AutoConfigurations
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.boot.security.oauth2.client.autoconfigure.OAuth2ClientAutoConfiguration
import org.springframework.boot.security.oauth2.client.autoconfigure.OAuth2ClientProperties
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import org.springframework.context.annotation.Configuration
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository

/**
 * A server with no Google client — `GOOGLE_CLIENT_ID` unset, as on a fresh installation that signs people in by password —
 * starts. Spring Boot refuses a registration of its own whose client id is empty, so the portal keeps the sign-in's clients
 * in `cruise.sign-in` and registers them itself ([SignInProviders], [SignInClients]). These contexts hold Spring Boot's
 * OAuth2 client configuration and the portal's sign-in, set up by the application's own `application.yml` from the
 * server's environment.
 */
class SignInClientsTest {
    private val springBootAlone =
        ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(OAuth2ClientAutoConfiguration::class.java))

    /** The portal's sign-in on a server whose environment holds [variables] and no other client of a sign-in service. */
    private fun portal(vararg variables: Pair<String, String>): ApplicationContextRunner {
        val environment = SIGN_IN_VARIABLES.associateWith { "" } + variables
        return springBootAlone
            .withInitializer(ConfigDataApplicationContextInitializer())
            .withUserConfiguration(SignInSettings::class.java, SignInProviders::class.java, SignInClients::class.java)
            .withPropertyValues(*environment.map { (name, value) -> "$name=$value" }.toTypedArray())
    }

    @Test
    fun `with no Google client the portal starts, offers no service and has no registration`() {
        portal().run { context ->
            assertThat(context).hasNotFailed()
            assertThat(context).hasSingleBean(ClientRegistrationRepository::class.java)
            assertThat(context.getBean(ClientRegistrationRepository::class.java).findByRegistrationId("google")).isNull()
            assertThat(context.getBean(SignInProviders::class.java).available()).isEmpty()
            assertThat(context).doesNotHaveBean(OAuth2ClientProperties::class.java)
        }
    }

    @Test
    fun `with a Google client its registration is the application's, and Spring Boot keeps the authorized clients as before`() {
        portal("GOOGLE_CLIENT_ID" to "google-id", "GOOGLE_CLIENT_SECRET" to "google-secret").run { context ->
            assertThat(context).hasNotFailed()
            val google = context.getBean(ClientRegistrationRepository::class.java).findByRegistrationId("google")
            assertThat(google?.clientId).isEqualTo("google-id")
            assertThat(context).hasSingleBean(OAuth2AuthorizedClientService::class.java)
            assertThat(context).doesNotHaveBean(OAuth2ClientProperties::class.java)
        }
    }

    /**
     * Why the clients are not under Spring Boot's `spring.security.oauth2.client.registration`: Spring Boot checks every
     * registration there when it starts — beside an application's own repository too — and refuses an empty client id.
     */
    @Test
    fun `under Spring Boot's own registrations an empty client id fails the start, even beside the portal's repository`() {
        for (runner in listOf(springBootAlone, portal())) {
            runner.withPropertyValues("$SPRING_GOOGLE.client-id=", "$SPRING_GOOGLE.client-secret=").run { context ->
                assertThat(context).hasFailed()
                assertThat(context.startupFailure).rootCause().hasMessageContaining("Client id")
            }
        }
    }

    /** `cruise.sign-in` bound as the application binds it. */
    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(SignInProviderProperties::class)
    class SignInSettings

    private companion object {
        const val SPRING_GOOGLE = "spring.security.oauth2.client.registration.google"

        /** The environment variables `application.yml` takes the sign-in's clients from. */
        val SIGN_IN_VARIABLES =
            listOf(
                "GOOGLE_CLIENT_ID",
                "GOOGLE_CLIENT_SECRET",
                "GITHUB_SIGN_IN_CLIENT_ID",
                "GITHUB_SIGN_IN_CLIENT_SECRET",
                "ATLASSIAN_SIGN_IN_CLIENT_ID",
                "ATLASSIAN_SIGN_IN_CLIENT_SECRET",
            )
    }
}
