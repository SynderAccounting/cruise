package com.synder.cruise.security

import java.time.Instant
import org.springframework.mock.web.MockHttpSession
import org.springframework.security.core.Authentication
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.core.context.SecurityContext
import org.springframework.security.core.context.SecurityContextImpl
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken
import org.springframework.security.oauth2.core.oidc.OidcIdToken
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser
import org.springframework.security.web.context.HttpSessionSecurityContextRepository

/** A browser's HTTP session holding [authentication] in its security context, where the filter chain loads it from. */
internal fun sessionHolding(authentication: Authentication): MockHttpSession =
    MockHttpSession().apply {
        setAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY, SecurityContextImpl(authentication))
    }

/**
 * What Google's sign-in of [signedIn] is to Spring: an address Google says is [verified] (null: it says nothing), from the
 * Google Workspace of [hostedDomain] (`hd`; null for an account no Workspace manages) — the company's, unless a test says otherwise.
 */
internal fun googleSignInOf(
    signedIn: String,
    verified: Boolean? = true,
    hostedDomain: String? = "acme.example",
): OAuth2AuthenticationToken {
    val idToken =
        OidcIdToken
            .withTokenValue("id-token")
            .subject("google-subject-1")
            .claim("email", signedIn)
            .issuedAt(Instant.now())
            .expiresAt(Instant.now().plusSeconds(3600))
            .claims { claims ->
                verified?.let { claims["email_verified"] = it }
                hostedDomain?.let { claims["hd"] = it }
            }.build()
    val authorities = listOf(SimpleGrantedAuthority("OIDC_USER"))
    return OAuth2AuthenticationToken(DefaultOidcUser(authorities, idToken), authorities, "google")
}

/**
 * The session a Google sign-in as [signedIn] leaves behind ([googleSignInOf]): before the portal's own success handler runs,
 * or — with [credentialsVersion], the account's version the handler recorded in it — after it took the sign-in.
 */
internal fun sessionAfterGoogleSignIn(
    signedIn: String,
    verified: Boolean? = true,
    hostedDomain: String? = "acme.example",
    credentialsVersion: Int? = null,
): MockHttpSession =
    sessionHolding(googleSignInOf(signedIn, verified, hostedDomain)).apply {
        credentialsVersion?.let { setAttribute(SessionCredentials.ATTRIBUTE, it) }
    }

/** The security context [session] holds: what the filter chain loads for the browser's next request. */
internal fun contextIn(session: MockHttpSession): SecurityContext? =
    session.getAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY) as SecurityContext?
