package com.synder.cruise.tenancy

import com.synder.cruise.security.domain.Roles
import com.synder.cruise.tenancy.service.TenantAccessService
import com.synder.cruise.tenancy.service.TenantGrant
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.security.core.GrantedAuthority
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.core.userdetails.User
import org.springframework.security.core.userdetails.UserDetails

/** A request's rights from the person's account and what [TenantAccessService] granted the request. */
class TenantAuthoritiesTest {
    private val project = Tenant(UUID.randomUUID(), UUID.randomUUID(), "acme-web")

    /** The authorities an account's `user_roles` give it, as the user details service builds them. */
    private fun account(vararg roles: String): List<GrantedAuthority> = roles.map { SimpleGrantedAuthority("ROLE_$it") }

    private fun held(authorities: Collection<GrantedAuthority>) = authorities.mapNotNull { it.authority }

    @Test
    fun `a member holds their platform roles and what the grant gives, none of the account's other roles`() {
        val grant = TenantGrant(project, setOf(Roles.MANAGER, Roles.QA), member = true)

        val rights = TenantAuthorities.of(account(Roles.ADMIN, Roles.USER, Roles.DEVELOPER, Roles.LEAD), grant)

        assertThat(held(rights)).containsExactlyInAnyOrder("ROLE_ADMIN", "ROLE_USER", "ROLE_MANAGER", "ROLE_QA")
    }

    @Test
    fun `a member does not manage the organization because their account says MANAGER`() {
        val grant = TenantGrant(project, setOf(Roles.DEVELOPER), member = true)

        val rights = TenantAuthorities.of(account(Roles.USER, Roles.MANAGER), grant)

        assertThat(held(rights)).containsExactlyInAnyOrder("ROLE_USER", "ROLE_DEVELOPER")
    }

    /** The project roles an account's own row still names are nobody's rights any more. */
    @Test
    fun `a person in no organization keeps only platform roles`() {
        val rights =
            TenantAuthorities.of(account(Roles.ADMIN, Roles.USER, Roles.LEAD, Roles.DEVELOPER, Roles.QA, Roles.MANAGER), TenantGrant.NOBODY)

        assertThat(held(rights)).containsExactlyInAnyOrder("ROLE_ADMIN", "ROLE_USER")
    }

    @Test
    fun `a role the portal has no level for is not taken from an account either`() {
        val rights = TenantAuthorities.of(account(Roles.USER, Roles.AGENT, "AUDITOR"), TenantGrant.NOBODY)

        assertThat(held(rights)).containsExactly("ROLE_USER")
    }

    /** A controller reads the request's rights from its `@AuthenticationPrincipal` as often as from the authentication. */
    @Test
    fun `a request's authentication holds its rights on the token and on the principal alike, and no password hash`() {
        val user =
            User
                .withUsername("kate@acme.example")
                .password("{bcrypt}\$2a\$10\$0123456789abcdefghijkl")
                .authorities("ROLE_USER", "ROLE_DEVELOPER", "ROLE_MANAGER")
                .build()

        val authentication =
            TenantAuthorities.authentication(
                user,
                TenantGrant(project, setOf(Roles.MANAGER, Roles.QA), member = true),
            )

        val principal = authentication.principal as UserDetails
        assertThat(authentication.isAuthenticated).isTrue()
        assertThat(held(authentication.authorities)).containsExactlyInAnyOrder("ROLE_USER", "ROLE_MANAGER", "ROLE_QA")
        assertThat(held(principal.authorities)).containsExactlyInAnyOrderElementsOf(held(authentication.authorities))
        assertThat(principal.username).isEqualTo("kate@acme.example")
        assertThat(principal.isEnabled).isTrue()
        assertThat(principal.password).isEmpty()
        assertThat(authentication.credentials).isNull()
    }

    @Test
    fun `the principal stays the account it copies in everything but its rights and its password`() {
        val user =
            User
                .withUsername("kate@acme.example")
                .password("")
                .authorities("ROLE_USER")
                .disabled(true)
                .accountLocked(true)
                .build()

        val principal =
            TenantAuthorities
                .authentication(
                    user,
                    TenantGrant.NOBODY,
                ).principal as UserDetails

        assertThat(principal.isEnabled).isFalse()
        assertThat(principal.isAccountNonLocked).isFalse()
        assertThat(principal.isAccountNonExpired).isTrue()
        assertThat(principal.isCredentialsNonExpired).isTrue()
    }
}
