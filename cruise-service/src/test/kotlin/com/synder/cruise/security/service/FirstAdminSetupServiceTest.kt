package com.synder.cruise.security.service

import com.synder.cruise.security.AccountRefusal
import com.synder.cruise.security.AllowedEmailDomains
import com.synder.cruise.security.domain.Role
import com.synder.cruise.security.domain.RoleScope
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.repository.RoleRepository
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.shared.exception.TooManyRequestsException
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.springframework.http.HttpStatus
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder
import org.springframework.transaction.support.TransactionOperations

/**
 * The first administrator of a new installation, made in the browser with the one-time code the portal's start writes to its
 * log while no account exists: offered only then, refused once any account exists — by the code's absence, and again by the
 * count under the lock —, the code spent by the account it made, and wrong codes held to a rate.
 */
class FirstAdminSetupServiceTest {
    /** How many accounts the database holds, as the setup reads it. */
    private var accounts = 0L
    private val saved = mutableListOf<User>()
    private val logged = mutableListOf<String>()
    private var locks = 0
    private val passwords = BCryptPasswordEncoder()

    private val users: UserRepository =
        mock(UserRepository::class.java) { call ->
            when (call.method.name) {
                "count" -> accounts
                "saveAndFlush" -> (call.arguments[0] as User).also { saved += it }
                else -> null
            }
        }
    private val roles: RoleRepository =
        mock(RoleRepository::class.java) { call ->
            if (call.method.name == "findByName") Role(call.arguments[0] as String, scope = RoleScope.PLATFORM) else null
        }

    private fun setup(
        domains: String = "*",
        onLock: () -> Unit = {},
    ) = FirstAdminSetupService(
        users = users,
        roles = roles,
        passwords = passwords,
        allowedEmailDomains = AllowedEmailDomains(domains),
        transactions = TransactionOperations.withoutTransaction(),
        lockAccounts = {
            locks++
            onLock()
        },
        frontendUrl = "http://localhost:3000",
        announce = logged::add,
        newCode = { CODE },
    )

    @Test
    fun `with no account the start makes a code, writes it to the log with the page, and the setup is offered`() {
        val setup = setup()

        setup.offer()

        assertThat(setup.needed()).isTrue()
        assertThat(logged)
            .singleElement()
            .asString()
            .contains(CODE)
            .contains("http://localhost:3000/setup")
    }

    @Test
    fun `with an account the start makes no code, offers nothing, and a request is refused before anything is read`() {
        accounts = 3
        val setup = setup()

        setup.offer()

        assertThat(setup.needed()).isFalse()
        assertThat(logged).isEmpty()
        assertRefused(HttpStatus.CONFLICT, FirstAdminSetupService.SETUP_DONE) { setup.create(CODE, ADMIN, PASSWORD, ADDRESS) }
        assertThat(locks).describedAs("nothing locked").isZero()
        assertThat(saved).isEmpty()
    }

    @Test
    fun `the right code makes a platform administrator with a confirmed address, and spends the code`() {
        val setup = setup().apply { offer() }

        val email = setup.create(CODE, " First.Admin@Acme.Example ", PASSWORD, ADDRESS)

        assertThat(email).isEqualTo(ADMIN)
        val made = saved.single()
        assertThat(made.email).isEqualTo(ADMIN)
        assertThat(made.roles.map { it.name }).containsExactlyInAnyOrder(Roles.ADMIN, Roles.USER)
        assertThat(made.enabled).isTrue()
        assertThat(made.emailVerifiedAt).isNotNull()
        assertThat(passwords.matches(PASSWORD, made.password)).describedAs("the password is kept as a bcrypt hash").isTrue()
        assertThat(locks).describedAs("the accounts are counted under the lock").isEqualTo(1)
        assertThat(setup.needed()).isFalse()
        assertRefused(HttpStatus.CONFLICT, FirstAdminSetupService.SETUP_DONE) { setup.create(CODE, "second@acme.example", PASSWORD, ADDRESS) }
    }

    @Test
    fun `the code is read in any case, with or without its dashes and spaces`() {
        val setup = setup().apply { offer() }

        setup.create(" abcd efgh-jkmn ", ADMIN, PASSWORD, ADDRESS)

        assertThat(saved).hasSize(1)
    }

    @Test
    fun `a wrong code is refused, and the code stays`() {
        val setup = setup().apply { offer() }

        assertRefused(HttpStatus.FORBIDDEN, FirstAdminSetupService.WRONG_CODE) { setup.create("ABCD-EFGH-JKMP", ADMIN, PASSWORD, ADDRESS) }

        assertThat(saved).isEmpty()
        assertThat(setup.needed()).isTrue()
    }

    @Test
    fun `an address the portal does not let in, or a password the rules refuse, is refused, and the code stays`() {
        val setup = setup(domains = "acme.example").apply { offer() }

        assertRefused(HttpStatus.FORBIDDEN, AccountRefusal.DOMAIN_NOT_ALLOWED) { setup.create(CODE, "admin@elsewhere.example", PASSWORD, ADDRESS) }
        assertRefused(HttpStatus.BAD_REQUEST, FirstAdminSetupService.PASSWORD_REFUSED) { setup.create(CODE, ADMIN, "short", ADDRESS) }

        assertThat(saved).isEmpty()
        assertThat(setup.needed()).isTrue()
    }

    /**
     * An account made some other way at the very moment of the request — an invitation, the SQL script — is found by the
     * count under the lock, and wins.
     */
    @Test
    fun `an account made at the same moment is found under the lock - the request is refused and the code is spent`() {
        val setup = setup(onLock = { accounts = 1 }).apply { offer() }

        assertRefused(HttpStatus.CONFLICT, FirstAdminSetupService.SETUP_DONE) { setup.create(CODE, ADMIN, PASSWORD, ADDRESS) }

        assertThat(saved).isEmpty()
        assertThat(setup.needed()).isFalse()
    }

    @Test
    fun `the setup is no longer offered once an account exists some other way, and a request is refused before its code is read`() {
        val setup = setup().apply { offer() }

        accounts = 1

        assertThat(setup.needed()).isFalse()
        assertRefused(HttpStatus.CONFLICT, FirstAdminSetupService.SETUP_DONE) { setup.create("WRONG", ADMIN, PASSWORD, ADDRESS) }
        assertThat(locks).isZero()
    }

    @Test
    fun `wrong codes from one address are held to a rate`() {
        val setup = setup().apply { offer() }

        repeat(FirstAdminSetupService.PER_ADDRESS) {
            assertRefused(HttpStatus.FORBIDDEN, FirstAdminSetupService.WRONG_CODE) { setup.create("WRONG", ADMIN, PASSWORD, ADDRESS) }
        }

        assertThatThrownBy { setup.create(CODE, ADMIN, PASSWORD, ADDRESS) }.isInstanceOf(TooManyRequestsException::class.java)
        assertThat(saved).isEmpty()
        setup.create(CODE, ADMIN, PASSWORD, "10.0.0.9")
        assertThat(saved).describedAs("another address is counted apart").hasSize(1)
    }

    /** Second security review: a ceiling shared by everybody let anybody hold a fresh public installation's setup in 429. */
    @Test
    fun `wrong codes from many addresses do not hold the page for everybody`() {
        val setup = setup().apply { offer() }

        repeat(200) { n ->
            assertRefused(
                HttpStatus.FORBIDDEN,
                FirstAdminSetupService.WRONG_CODE,
            ) { setup.create("WRONG", ADMIN, PASSWORD, "10.1.${n / 250}.${n % 250}") }
        }

        setup.create(CODE, ADMIN, PASSWORD, "10.9.9.9")
        assertThat(saved).hasSize(1)
    }

    @Test
    fun `a code is twelve letters and digits that cannot be mistaken for one another, in three groups`() {
        val codes = (1..50).map { FirstAdminSetupService.randomCode() }

        codes.forEach { assertThat(it).matches("[A-HJKMNP-Z2-9]{4}-[A-HJKMNP-Z2-9]{4}-[A-HJKMNP-Z2-9]{4}") }
        assertThat(codes.toSet()).hasSize(50)
    }

    private fun assertRefused(
        status: HttpStatus,
        code: String,
        call: () -> Unit,
    ) {
        assertThatThrownBy(call)
            .isInstanceOfSatisfying(AccountRefusal::class.java) {
                assertThat(it.status).isEqualTo(status)
                assertThat(it.code).isEqualTo(code)
            }
    }

    private companion object {
        const val CODE = "ABCD-EFGH-JKMN"
        const val ADMIN = "first.admin@acme.example"
        const val PASSWORD = "a-long-enough-password"
        const val ADDRESS = "10.0.0.1"
    }
}
