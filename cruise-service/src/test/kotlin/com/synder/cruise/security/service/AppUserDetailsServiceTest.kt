package com.synder.cruise.security.service

import com.synder.cruise.security.domain.User
import com.synder.cruise.security.repository.UserRepository
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.springframework.security.core.userdetails.UsernameNotFoundException

/** The account behind a sign-in, a token or a session: found by its address in any case, named as it is stored. */
class AppUserDetailsServiceTest {
    private val users: UserRepository = mock(UserRepository::class.java)
    private val service = AppUserDetailsService(users)

    @Test
    fun `an address typed in another case finds the account, named as it is stored`() {
        `when`(users.findAllByEmailInAnyCase("KATE@Backend.com")).thenReturn(listOf(User(email = "kate@acme.example", password = "hash")))

        val details = service.loadUserByUsername(" KATE@Backend.com ".trim())

        assertThat(details.username).isEqualTo("kate@acme.example")
        assertThat(details.password).isEqualTo("hash")
    }

    /** Every request's token names the stored address: one statement, the exact one, as before. */
    @Test
    fun `the address as stored is looked up first, and alone`() {
        `when`(users.findByEmail("kate@acme.example")).thenReturn(User(email = "kate@acme.example"))

        assertThat(service.loadUserByUsername("kate@acme.example").username).isEqualTo("kate@acme.example")
        verify(users, never()).findAllByEmailInAnyCase(anyString())
    }

    @Test
    fun `an address nobody has, in any case, is not found`() {
        assertThatThrownBy { service.loadUserByUsername("nobody@acme.example") }.isInstanceOf(UsernameNotFoundException::class.java)
    }
}
