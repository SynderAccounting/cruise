package com.synder.cruise.tenancy

import com.synder.cruise.security.domain.Roles
import com.synder.cruise.tenancy.service.TenantAccessService
import com.synder.cruise.tenancy.service.TenantGrant
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.GrantedAuthority
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.core.userdetails.User
import org.springframework.security.core.userdetails.UserDetails

/**
 * A request's rights: the person's platform roles, MANAGER when they run the organization, and the roles they hold in
 * the request's project. A person in no organization holds platform roles only: the project roles an
 * account's own row may still name (`user_roles`, from before organizations) are nobody's rights any more.
 *
 * MANAGER comes from an organization's membership and nowhere else: an account's row may name it (`user_roles` takes
 * any role), and a person in no organization does not get it from there. Roles are kept by allow-list, as [TenantAccessService]
 * keeps a project's: an organization's role, or a role the portal has no level for, is never taken from the account.
 */
object TenantAuthorities {
    private const val PREFIX = "ROLE_"

    fun of(
        account: Collection<GrantedAuthority>,
        grant: TenantGrant,
    ): Collection<GrantedAuthority> {
        val platform = account.filter { it.role() in Roles.PLATFORM_ROLES }
        return platform + grant.roles.map { SimpleGrantedAuthority("$PREFIX$it") }
    }

    /**
     * The authentication of a request [user] makes under [grant]: the request's rights ([of]) on the token and on its
     * principal alike, so a controller's `@AuthenticationPrincipal` and the authentication never disagree. The principal
     * is a copy of the account holding those rights instead of the account's roles, and no password hash; its username and
     * whether it is enabled stay the account's.
     */
    fun authentication(
        user: UserDetails,
        grant: TenantGrant,
    ): UsernamePasswordAuthenticationToken {
        val rights = of(user.authorities, grant)
        val principal =
            User
                .withUserDetails(user)
                .password("")
                .authorities(rights)
                .build()
        return UsernamePasswordAuthenticationToken.authenticated(principal, null, rights)
    }

    /** The role an authority grants: `ROLE_QA` grants QA. */
    private fun GrantedAuthority.role(): String? = authority?.removePrefix(PREFIX)
}
