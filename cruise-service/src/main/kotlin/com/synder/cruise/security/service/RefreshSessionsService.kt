package com.synder.cruise.security.service

import com.synder.cruise.security.jwt.JwtTokenProvider
import com.synder.cruise.security.jwt.RefreshGrant
import com.synder.cruise.security.repository.UserRepository
import java.sql.Timestamp
import java.time.Duration
import java.time.Instant
import java.util.UUID
import mu.KotlinLogging
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

private val logger = KotlinLogging.logger {}

/**
 * Refresh tokens used once, and sessions ended on the server (a security hardening).
 *
 * Each refresh token the portal issues is a row of `refresh_tokens`: its id (the token's `jti`) and the sign-in it belongs to
 * (`sid`, shared by every token refreshed from that sign-in). A refresh uses its token's row and writes the next one
 * ([rotate]). A token used again later than [GRACE] after its first use is a copy — only one holder can have refreshed with
 * it — so its whole session ends, the thief's and the owner's alike, and the owner signs in again. Within [GRACE] it is two
 * tabs or two processes of one person refreshing at the same moment, and both get a token. Signing out ends the session
 * ([signOut]). A change of the account's credentials still ends every session ([com.synder.cruise.security.jwt.CredentialsVersion]).
 *
 * A refresh token with no id carries no session — this portal issues none — and is refused.
 */
@Service
class RefreshSessionsService(
    private val jdbc: JdbcTemplate,
    private val users: UserRepository,
    private val tokens: JwtTokenProvider,
) {
    /** A refresh token of a new sign-in of [email] at its credentials version [credentialsVersion]: a session of its own. */
    @Transactional
    fun signIn(
        email: String,
        credentialsVersion: Int,
    ): String {
        val userId = userIdOf(email)
        // Each sign-in sweeps the account's own rows that can no longer be used: the table holds live sessions only.
        jdbc.update("DELETE FROM refresh_tokens WHERE user_id = ? AND expires_at < ?", userId, Timestamp.from(Instant.now()))
        val grant = RefreshGrant(UUID.randomUUID(), UUID.randomUUID())
        record(userId, grant)
        return tokens.generateRefreshToken(email, credentialsVersion, grant)
    }

    /**
     * The next refresh token of [token]'s session, [token] used up — for [email] at its credentials version
     * [credentialsVersion], which the caller has checked. Refused ([RefreshRefused]) for a token with no session, one whose
     * session has ended, that no row knows, or that was used before — then its session ends with it. The ending is written
     * even though the refresh is refused.
     */
    @Transactional(noRollbackFor = [RefreshRefused::class])
    fun rotate(
        token: String,
        email: String,
        credentialsVersion: Int,
    ): String {
        val userId = userIdOf(email)
        val grant = tokens.refreshGrantOf(token) ?: throw RefreshRefused(ENDED)
        use(grant)
        val next = RefreshGrant(UUID.randomUUID(), grant.session)
        record(userId, next)
        return tokens.generateRefreshToken(email, credentialsVersion, next)
    }

    /**
     * Ends [token]'s session: none of its refresh tokens is used again. A token this portal did not sign, that has expired or
     * that carries no session ends nothing — it already opens nothing.
     */
    @Transactional
    fun signOut(token: String) {
        if (!tokens.validateToken(token) || tokens.getTokenType(token) != "refresh") return
        val grant = tokens.refreshGrantOf(token) ?: return
        end(grant.session)
        logger.info { "Refresh session ${grant.session} ended by signing out" }
    }

    /**
     * Deletes every account's refresh tokens past their expiry, as each sign-in deletes its own account's ([signIn]): such a
     * token refreshes nothing, and an ended session's mark stays on the rows that could still be used. Answers how many.
     */
    @Transactional
    fun sweep(now: Instant = Instant.now()): Int = jdbc.update("DELETE FROM refresh_tokens WHERE expires_at < ?", Timestamp.from(now))

    private fun use(grant: RefreshGrant) {
        val usedAt =
            jdbc
                .query("SELECT used_at FROM refresh_tokens WHERE id = ? FOR UPDATE", { rs, _ -> Holder(rs.getTimestamp("used_at")) }, grant.id)
                .singleOrNull() ?: throw RefreshRefused(ENDED)
        if (ended(grant.session)) throw RefreshRefused(ENDED)
        val first = usedAt.at
        if (first == null) {
            jdbc.update("UPDATE refresh_tokens SET used_at = ? WHERE id = ?", Timestamp.from(Instant.now()), grant.id)
            return
        }
        if (Duration.between(first.toInstant(), Instant.now()) <= GRACE) return
        end(grant.session)
        logger.warn {
            "Refresh token ${grant.id} used again ${Duration.between(
                first.toInstant(),
                Instant.now(),
            )} after its first use: session ${grant.session} ended"
        }
        throw RefreshRefused(REUSED)
    }

    private fun record(
        userId: UUID,
        grant: RefreshGrant,
    ) {
        jdbc.update(
            "INSERT INTO refresh_tokens (id, user_id, session_id, expires_at) VALUES (?, ?, ?, ?)",
            grant.id,
            userId,
            grant.session,
            Timestamp.from(Instant.now().plusMillis(tokens.refreshTokenLifetimeMs())),
        )
    }

    private fun ended(session: UUID): Boolean =
        jdbc.queryForObject(
            "SELECT EXISTS (SELECT 1 FROM refresh_tokens WHERE session_id = ? AND revoked_at IS NOT NULL)",
            Boolean::class.java,
            session,
        ) == true

    private fun end(session: UUID) {
        jdbc.update("UPDATE refresh_tokens SET revoked_at = ? WHERE session_id = ? AND revoked_at IS NULL", Timestamp.from(Instant.now()), session)
    }

    private fun userIdOf(email: String): UUID = users.findByEmail(email)?.id ?: throw IllegalArgumentException("User not found")

    private class Holder(
        val at: Timestamp?,
    )

    companion object {
        /** How long after its first use a refresh token is still another tab's or process's, not a copy's. */
        val GRACE: Duration = Duration.ofSeconds(60)

        const val ENDED = "This session has ended: sign in again"
        const val REUSED = "This session was ended because its refresh token was used twice: sign in again"
    }
}
