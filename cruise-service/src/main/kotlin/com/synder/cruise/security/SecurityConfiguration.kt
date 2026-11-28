package com.synder.cruise.security

import com.synder.cruise.configuration.CorsOrigins
import com.synder.cruise.delivery.github.webhook.GitHubAppProperties
import com.synder.cruise.integration.jira.atlassian.JiraAtlassianProperties
import com.synder.cruise.security.domain.SignInProvider
import com.synder.cruise.security.jwt.JwtAuthenticationFilter
import com.synder.cruise.security.service.ProviderUserService
import jakarta.servlet.http.HttpServletRequest
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.boot.web.servlet.FilterRegistrationBean
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.HttpMethod
import org.springframework.security.authentication.AuthenticationManager
import org.springframework.security.authentication.ProviderManager
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity
import org.springframework.security.core.userdetails.UserDetailsService
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.security.oauth2.client.web.DefaultOAuth2AuthorizationRequestResolver
import org.springframework.security.oauth2.client.web.HttpSessionOAuth2AuthorizedClientRepository
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestResolver
import org.springframework.security.oauth2.client.web.OAuth2AuthorizedClientRepository
import org.springframework.security.oauth2.client.web.OAuth2LoginAuthenticationFilter
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest
import org.springframework.security.oauth2.core.endpoint.OAuth2ParameterNames
import org.springframework.security.web.SecurityFilterChain
import org.springframework.security.web.access.AccessDeniedHandler
import org.springframework.security.web.access.AccessDeniedHandlerImpl
import org.springframework.security.web.access.RequestMatcherDelegatingAccessDeniedHandler
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher
import org.springframework.security.web.util.matcher.RequestMatcher
import org.springframework.web.cors.CorsConfiguration
import org.springframework.web.cors.CorsConfigurationSource
import org.springframework.web.cors.UrlBasedCorsConfigurationSource

@Configuration
@EnableWebSecurity
@EnableMethodSecurity
@EnableConfigurationProperties(SignInProviderProperties::class, JiraAtlassianProperties::class, GitHubAppProperties::class)
class SecurityConfiguration(
    private val jwtAuthenticationFilter: JwtAuthenticationFilter,
    private val agentTokenAuthenticationFilter: AgentTokenAuthenticationFilter,
    private val oAuth2SuccessHandler: OAuth2AuthenticationSuccessHandler,
    private val signInFailureHandler: SignInFailureHandler,
    private val signInProviders: SignInProviders,
    private val providerUserService: ProviderUserService,
    private val signInIntents: SignInIntents,
    private val apiAuthenticationEntryPoint: ApiAuthenticationEntryPoint,
    private val apiAccessDeniedHandler: ApiAccessDeniedHandler,
    private val corsOrigins: CorsOrigins,
    private val securityContexts: SecurityContexts,
    private val jiraConnectCallbackFilter: JiraConnectCallbackFilter,
    private val gitHubAppCallbackFilter: GitHubAppCallbackFilter,
) {
    @Bean
    fun securityFilterChain(http: HttpSecurity): SecurityFilterChain =
        // Sessions are made as they are needed — Google sign-in needs one — which is Spring's default, and the policy is left
        // unset on purpose: setting it, to that default even, puts SessionManagementFilter in the chain, which takes an
        // authentication a request ends up with and finds no saved context for as a sign-in that has just happened, and saves
        // it into the HTTP session. That was every access token's user and every agent: a new session, its cookie good for
        // that authentication, for each agent poll and CLI call that came without one.
        // The repository the chain keeps who a browser is in is Spring's own default, set here explicitly: the Google
        // sign-in's handler clears a sign-in it refuses through the same one (SecurityContexts).
        http
            .securityContext { it.securityContextRepository(securityContexts.repository) }
            .cors { it.configurationSource(corsConfigurationSource()) }
            .csrf { it.disable() }
            .authorizeHttpRequests { auth ->
                // The health check alone is public: the compose healthchecks and the deploy wait on it, and its details
                // show only to someone signed in. The rest of the actuator — the server's metrics, its build — is a
                // platform ADMIN's: a session on the server reaches the service directly, past nginx's own refusal.
                auth
                    .requestMatchers("/actuator/health", "/actuator/health/**")
                    .permitAll()
                    .requestMatchers("/actuator/**")
                    .hasRole("ADMIN")
                    .requestMatchers("/api/auth/login", "/api/auth/refresh", "/api/auth/logout", "/api/auth/options")
                    .permitAll()
                    .requestMatchers("/api/auth/oauth2/exchange")
                    .permitAll()
                    // The setup page of a new installation (FirstAdminController): nobody has an account yet.
                    .requestMatchers("/api/auth/first-admin")
                    .permitAll()
                    // The mailed link of an Atlassian sign-in: nobody is signed in yet.
                    .requestMatchers(SignInIntents.CONFIRM_PATH)
                    .permitAll()
                    // Making an account and its mailed links (AccountController): nobody is signed in yet.
                    .requestMatchers(
                        "/api/auth/signup",
                        "/api/auth/email/resend",
                        "/api/auth/email/verify",
                        "/api/auth/password/forgot",
                        "/api/auth/password/reset",
                    ).permitAll()
                    // An invitation's card, read by its link's token (InvitationController): nobody need be signed in yet.
                    .requestMatchers("/api/invitations/preview")
                    .permitAll()
                    .requestMatchers("/login/oauth2/**", "/oauth2/**")
                    .permitAll()
                    // A browser's WebSocket handshake cannot carry the access token; its STOMP CONNECT frame does, and
                    // StompAuthenticationInterceptor holds that frame to the API's rule.
                    .requestMatchers("/ws/**")
                    .permitAll()
                    .requestMatchers("/api/slack/**")
                    .permitAll()
                    // The GitHub App's webhook: GitHub signs each delivery, and nothing unsigned is taken.
                    .requestMatchers(HttpMethod.POST, "/api/github/webhook")
                    .permitAll()
                    .requestMatchers("/api/agent/**")
                    .hasRole("AGENT")
                    // The platform's administration: a platform ADMIN's alone, whatever organization they are in and its state
                    // (JwtAuthenticationFilter runs these requests as nobody, with the account's platform roles).
                    .requestMatchers("/api/admin/**")
                    .hasRole("ADMIN")
                    .requestMatchers("/api/**")
                    .authenticated()
                    .anyRequest()
                    .authenticated()
            }.exceptionHandling { handling ->
                // API callers get JSON refusals; browsers navigating to a page keep oauth2Login's redirect (its mapping is added at
                // build time, whatever the DSL order). Requests matching neither mapping fall back to the JSON 401 on purpose.
                val api = PathPatternRequestMatcher.withDefaults().matcher("/api/**")
                handling
                    .defaultAuthenticationEntryPointFor(apiAuthenticationEntryPoint, api)
                    // Explicit handler = no oauth2Login FACTOR_* re-authentication wrapper; this app has no factor-based rules.
                    .accessDeniedHandler(
                        RequestMatcherDelegatingAccessDeniedHandler(
                            linkedMapOf<RequestMatcher, AccessDeniedHandler>(api to apiAccessDeniedHandler),
                            AccessDeniedHandlerImpl(),
                        ),
                    )
            }.oauth2Login { oauth2 ->
                oauth2
                    // Google's registration and those of the services set up.
                    .clientRegistrationRepository(signInProviders.registrations)
                    .successHandler(oAuth2SuccessHandler)
                    .failureHandler(signInFailureHandler)
                    .authorizedClientRepository(authorizedClientRepository())
                    .authorizationEndpoint { endpoint ->
                        endpoint.authorizationRequestResolver(authorizationRequestResolver())
                    }
                    // GitHub's sign-in reads which address GitHub verified; Google's is OpenID Connect, and unchanged.
                    .userInfoEndpoint { userInfo -> userInfo.userService(providerUserService) }
            }
            // Connect with Atlassian's return shares the sign-in's callback, Connect the GitHub App's GitHub's:
            // each taken by its state before the sign-in's filter, which would refuse a state it never issued.
            .addFilterBefore(jiraConnectCallbackFilter, OAuth2LoginAuthenticationFilter::class.java)
            .addFilterBefore(gitHubAppCallbackFilter, OAuth2LoginAuthenticationFilter::class.java)
            .addFilterBefore(jwtAuthenticationFilter, UsernamePasswordAuthenticationFilter::class.java)
            // After the JWT filter, never before it: that one judges the context loaded from the browser's session and clears
            // one holding anything but a sign-in, which an agent's authentication set before it would be.
            .addFilterAfter(agentTokenAuthenticationFilter, JwtAuthenticationFilter::class.java)
            .build()

    /**
     * The JWT filter is a bean, and Spring Boot registers every filter bean as a servlet filter of its own as well, run on
     * every request outside the security chain too. That registration is switched off: the filter sets the request's
     * tenant, and runs where [securityFilterChain] puts it and nowhere else.
     */
    @Bean
    fun jwtAuthenticationFilterRegistration(): FilterRegistrationBean<JwtAuthenticationFilter> =
        FilterRegistrationBean(jwtAuthenticationFilter).apply { isEnabled = false }

    /** The agent API's filter runs in the security chain only, as the JWT filter does ([jwtAuthenticationFilterRegistration]). */
    @Bean
    fun agentTokenAuthenticationFilterRegistration(): FilterRegistrationBean<AgentTokenAuthenticationFilter> =
        FilterRegistrationBean(agentTokenAuthenticationFilter).apply { isEnabled = false }

    /** Connect with Atlassian's return runs in the security chain only, before the sign-in's filter ([securityFilterChain]). */
    @Bean
    fun jiraConnectCallbackFilterRegistration(): FilterRegistrationBean<JiraConnectCallbackFilter> =
        FilterRegistrationBean(jiraConnectCallbackFilter).apply { isEnabled = false }

    /** Connect the GitHub App's return runs in the security chain only, as Connect with Atlassian's does. */
    @Bean
    fun gitHubAppCallbackFilterRegistration(): FilterRegistrationBean<GitHubAppCallbackFilter> =
        FilterRegistrationBean(gitHubAppCallbackFilter).apply { isEnabled = false }

    /**
     * Each service's authorization request with what it wants besides the standard parameters: Google's account chooser on
     * every login (prompt=select_account), so people with several Google sessions (personal and corporate) always pick
     * one; Atlassian's `audience` and `prompt` from `cruise.sign-in.atlassian`. A request that starts Link in My
     * Profile carries `?link=`: its code is kept in the browser's session for the sign-in's handler ([SignInIntents]).
     */
    private fun authorizationRequestResolver(): OAuth2AuthorizationRequestResolver {
        val resolver = DefaultOAuth2AuthorizationRequestResolver(signInProviders.registrations, "/oauth2/authorization")
        resolver.setAuthorizationRequestCustomizer { builder ->
            var registrationId: String? = null
            builder.attributes { attributes -> registrationId = attributes[OAuth2ParameterNames.REGISTRATION_ID] as? String }
            val extra =
                when (val provider = SignInProvider.ofRegistration(registrationId)) {
                    SignInProvider.GOOGLE, null -> mapOf("prompt" to "select_account")
                    else -> signInProviders.authorizationParameters(provider)
                }
            builder.additionalParameters { params -> params.putAll(extra) }
        }
        return object : OAuth2AuthorizationRequestResolver {
            override fun resolve(request: HttpServletRequest): OAuth2AuthorizationRequest? = kept(request, resolver.resolve(request))

            override fun resolve(
                request: HttpServletRequest,
                clientRegistrationId: String,
            ): OAuth2AuthorizationRequest? = kept(request, resolver.resolve(request, clientRegistrationId))

            /** Every authorization request keeps its `?link=` code for its own service, or forgets one kept before. */
            private fun kept(
                request: HttpServletRequest,
                authorization: OAuth2AuthorizationRequest?,
            ): OAuth2AuthorizationRequest? =
                authorization?.also {
                    signInIntents.keepLinkCode(request, it.getAttribute<String>(OAuth2ParameterNames.REGISTRATION_ID))
                }
        }
    }

    /**
     * Where Spring keeps a Google sign-in's authorized client — Google's own tokens of it — once the login has taken them:
     * in the browser's HTTP session, which a refused or failed sign-in ends at once and which ends by
     * itself half an hour after its last use. The portal signs in with Google and never calls Google with those tokens.
     * Spring's default kept them in memory under the Google account, for every account that ever reached the callback —
     * refused ones included — until the portal restarted. A bean, so Spring Boot makes no repository of its own beside it.
     */
    @Bean
    fun authorizedClientRepository(): OAuth2AuthorizedClientRepository = HttpSessionOAuth2AuthorizedClientRepository()

    @Bean
    fun corsConfigurationSource(): CorsConfigurationSource {
        val config = CorsConfiguration()
        // The same list MVC and the WebSocket endpoint read: this filter answers every cross-origin request first.
        config.allowedOrigins = corsOrigins.list
        // PATCH: the Members page's change of a person (/api/org/members/{id}).
        config.allowedMethods = listOf("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS")
        config.allowedHeaders = listOf("*")
        config.allowCredentials = true
        val source = UrlBasedCorsConfigurationSource()
        source.registerCorsConfiguration("/**", config)
        return source
    }

    @Bean
    fun passwordEncoder(): PasswordEncoder = BCryptPasswordEncoder()

    /**
     * The password sign-in's authentication ([PasswordSignIn]): one bcrypt whatever the address typed, and an account's
     * state asked only once its password is right.
     */
    @Bean
    fun authenticationManager(
        userDetailsService: UserDetailsService,
        passwordEncoder: PasswordEncoder,
    ): AuthenticationManager = ProviderManager(PasswordSignIn(userDetailsService, passwordEncoder))
}
