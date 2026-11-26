package com.synder.cruise.security.service

import com.synder.cruise.security.repository.UserRepository
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.core.userdetails.UserDetails
import org.springframework.security.core.userdetails.UserDetailsService
import org.springframework.security.core.userdetails.UsernameNotFoundException
import org.springframework.stereotype.Service

/**
 * The portal's account behind a sign-in, a token's subject or a browser session's Google sign-in. An email's case is not its
 * identity (no two accounts differ by case alone): the address as stored is found first, else the one account
 * that spells it in another case — and the details are always the account's own, stored spelling, which every token is
 * made for and every membership is looked up by. They carry the account's credentials version ([PortalUserDetails]): a
 * token made at another no longer stands.
 */
@Service
class AppUserDetailsService(
    private val userRepository: UserRepository,
) : UserDetailsService {
    override fun loadUserByUsername(email: String): UserDetails {
        val user =
            userRepository.findByEmail(email)
                ?: userRepository.findAllByEmailInAnyCase(email.trim()).singleOrNull()
                ?: throw UsernameNotFoundException("User not found: $email")

        return PortalUserDetails(
            username = user.email,
            password = user.password ?: "",
            enabled = user.enabled,
            authorities = user.roles.map { SimpleGrantedAuthority("ROLE_${it.name}") },
            credentialsVersion = user.credentialsVersion,
        )
    }
}
