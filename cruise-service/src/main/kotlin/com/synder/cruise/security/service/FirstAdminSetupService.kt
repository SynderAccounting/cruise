package com.synder.cruise.security.service

import com.synder.cruise.security.AccountRefusal
import com.synder.cruise.security.AllowedEmailDomains
import com.synder.cruise.security.KeyedRateLimit
import com.synder.cruise.security.domain.AuthProvider
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.repository.RoleRepository
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.shared.exception.TooManyRequestsException
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Instant
import mu.KotlinLogging
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.event.EventListener
import org.springframework.http.HttpStatus
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.stereotype.Service
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionOperations
import org.springframework.transaction.support.TransactionTemplate

private val logger = KotlinLogging.logger {}

/**
 * The first platform administrator of a new installation, made in the browser. While the database holds no account at
 * all, the portal's start makes a one-time setup code, keeps it in memory only and writes it to its log ([offer]);
 * whoever started the portal reads it there and enters it on the setup page with the administrator's address and password
 * ([create]). The code proves access to the server's log, as running `scripts/first-admin.sql` proves access to its
 * database — the script still works, for an installation that prefers it.
 *
 * Inert wherever an account exists: no code is made, [needed] is false, and [create] refuses (409) before it reads what
 * was sent. The emptiness is counted again in the transaction that makes the account, under a lock of the accounts' table
 * that holds every other insert back: two requests at once make one administrator, and an account made meanwhile some
 * other way — an invitation, the script — wins and spends the code. A start that finds no account again makes a new code;
 * the old one went with the process. Wrong codes are held to a rate per client address.
 */
@Service
class FirstAdminSetupService(
    private val users: UserRepository,
    private val roles: RoleRepository,
    private val passwords: PasswordEncoder,
    private val allowedEmailDomains: AllowedEmailDomains,
    private val transactions: TransactionOperations,
    /** Locks the accounts' table until the transaction ends, against every insert. */
    private val lockAccounts: () -> Unit,
    /** Where the portal's pages are, for the log line's address of the setup page; empty: the line names the path alone. */
    private val frontendUrl: String,
    /** Where the code is written: the log. */
    private val announce: (String) -> Unit,
    private val newCode: () -> String = ::randomCode,
) {
    @Autowired
    constructor(
        users: UserRepository,
        roles: RoleRepository,
        passwords: PasswordEncoder,
        allowedEmailDomains: AllowedEmailDomains,
        transactionManager: PlatformTransactionManager,
        jdbc: JdbcTemplate,
        @Value("\${app.frontend-url:}") frontendUrl: String,
    ) : this(
        users,
        roles,
        passwords,
        allowedEmailDomains,
        TransactionTemplate(transactionManager),
        { jdbc.execute(LOCK_ACCOUNTS) },
        frontendUrl,
        { message -> logger.warn { message } },
    )

    /** The code while the setup is open; null once an account exists, or when the start found one. */
    @Volatile
    private var code: String? = null

    // Per address only: a ceiling shared by everybody let anybody hold a fresh public installation's setup page in 429. The code
    // (60 bits) is not guessed at ten tries a minute from however many addresses.
    private val wrongCodes = KeyedRateLimit(perKey = PER_ADDRESS, overall = Int.MAX_VALUE)

    /** At the start: with no account at all, a new code, written to the log with the page to enter it on. */
    @EventListener(ApplicationReadyEvent::class)
    fun offer() {
        try {
            if (users.count() > 0) return
            val made = newCode()
            code = made
            announce(announcement(made))
        } catch (e: Exception) {
            // The portal starts whatever happens here: scripts/first-admin.sql still makes the administrator.
            logger.warn(e) { "Could not offer the first administrator's setup: ${e.message}" }
        }
    }

    /** Whether the setup page may be used now: the start made a code, and still no account exists. */
    fun needed(): Boolean {
        if (code == null) return false
        if (users.count() == 0L) return true
        code = null
        return false
    }

    /**
     * Makes the first platform administrator — [email] with [password], ADMIN and USER, the address confirmed — when [given]
     * is the code in the log and still no account exists; answers the account's address. Refused ([AccountRefusal]): 409
     * once an account exists, 403 for a wrong code or an address the portal does not let in, 400 for a password the rules
     * refuse; 429 for too many tries from [clientAddress].
     */
    fun create(
        given: String,
        email: String,
        password: String,
        clientAddress: String,
    ): String {
        // Once an account exists, made after the start some other way, nothing sent is read: the setup is over.
        val expected = code?.takeIf { needed() } ?: throw done()
        wrongCodes.acquire(clientAddress)?.let { throw TooManyRequestsException(it) }
        if (!sameCode(given, expected)) {
            throw AccountRefusal(
                HttpStatus.FORBIDDEN,
                WRONG_CODE,
                "That is not the setup code in the portal's log. Copy it from the line that names it.",
            )
        }
        val address = AccountCreation.normalized(email)
        if (!allowedEmailDomains.allows(address)) throw AccountRefusal.domainNotAllowed(allowedEmailDomains)
        PasswordRules.problemWith(password)?.let { throw AccountRefusal(HttpStatus.BAD_REQUEST, PASSWORD_REFUSED, it) }
        val made =
            transactions.execute {
                lockAccounts()
                if (users.count() > 0) return@execute false
                val admin =
                    User(email = address, password = passwords.encode(password), authProvider = AuthProvider.LOCAL, emailVerifiedAt = Instant.now())
                listOf(Roles.ADMIN, Roles.USER).forEach { name ->
                    admin.roles.add(roles.findByName(name) ?: throw IllegalStateException("Role $name not found"))
                }
                users.saveAndFlush(admin)
                true
            } == true
        code = null
        if (!made) throw done()
        logger.info { "First administrator $address made on the setup page; the setup code is spent" }
        return address
    }

    private fun announcement(made: String): String {
        val page = frontendUrl.trimEnd('/') + SETUP_PATH
        return "\n$RULE\n" +
            "No account exists yet. Make the first administrator: open $page and enter the setup code\n\n" +
            "    Setup code: $made\n\n" +
            "It works once, and only until an account exists; a restart makes a new one.\n" +
            RULE
    }

    private fun done() = AccountRefusal(HttpStatus.CONFLICT, SETUP_DONE, "This portal has its administrator already: sign in.")

    companion object {
        const val SETUP_DONE = "SETUP_DONE"
        const val WRONG_CODE = "SETUP_CODE_WRONG"
        const val PASSWORD_REFUSED = "PASSWORD_REFUSED"

        /** The setup page's path in the UI. */
        const val SETUP_PATH = "/setup"

        /** Tries a minute from one client address. */
        const val PER_ADDRESS = 10

        /** Holds back every other insert of an account until the transaction that makes the administrator ends. */
        internal const val LOCK_ACCOUNTS = "LOCK TABLE users IN SHARE ROW EXCLUSIVE MODE"

        /** Letters and digits nobody misreads: no 0, O, 1, I or L. */
        private const val ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789"
        private const val GROUPS = 3
        private const val GROUP_LENGTH = 4
        private val RULE = "=".repeat(100)
        private val random = SecureRandom()

        /** A new code: three groups of four of [ALPHABET], dash-separated — about 59 bits. */
        fun randomCode(): String =
            (1..GROUPS).joinToString("-") {
                (1..GROUP_LENGTH).map { ALPHABET[random.nextInt(ALPHABET.length)] }.joinToString("")
            }

        /** Whether [given] is [expected], read in any case and without dashes or spaces, compared in constant time. */
        private fun sameCode(
            given: String,
            expected: String,
        ): Boolean = MessageDigest.isEqual(canonical(given).toByteArray(), canonical(expected).toByteArray())

        private fun canonical(code: String): String = code.uppercase().filter { it.isLetterOrDigit() }
    }
}
