package com.synder.cruise.security.service

import org.springframework.security.core.GrantedAuthority
import org.springframework.security.core.userdetails.User

/**
 * The portal's account as Spring Security holds it ([AppUserDetailsService]): Spring's own user, and the account's
 * credentials version — a token of the portal's made at another no longer stands
 * ([com.synder.cruise.security.jwt.CredentialsVersion]).
 */
class PortalUserDetails(
    username: String,
    password: String,
    enabled: Boolean,
    authorities: Collection<GrantedAuthority>,
    val credentialsVersion: Int,
) : User(username, password, enabled, true, true, true, authorities)
