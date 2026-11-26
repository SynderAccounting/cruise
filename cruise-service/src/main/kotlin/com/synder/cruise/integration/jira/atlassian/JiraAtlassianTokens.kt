package com.synder.cruise.integration.jira.atlassian

import com.synder.cruise.integration.IntegrationException
import java.security.MessageDigest
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import mu.KotlinLogging
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Component

private val logger = KotlinLogging.logger {}

/**
 * The access tokens of the organizations' Jira connections through Atlassian, held in memory for the hour each
 * lives and refreshed a minute before it ends — one refresh at a time per organization, and never beside a connect or a
 * disconnect of it ([exclusive]).
 *
 * Atlassian rotates refresh tokens: every refresh spends the one it was given and answers a new one, which is saved at once
 * — only while the organization's row still holds the connection refreshed ([JiraAtlassianConnections.rotate]), so it never
 * brings back a removed connection or overwrites a new one. The newest is also kept here with the ones it replaced: a
 * caller that read the row before the save — in a transaction that still sees it as it was — must not spend a token
 * Atlassian no longer takes. A caller still holding a connection replaced or removed since is refused instead, to try again.
 *
 * A refresh token Atlassian refused is remembered: every Jira call presenting it fails at once, saying to connect again,
 * without asking Atlassian — and without retries — until a new connection is made.
 */
@Component
class JiraAtlassianTokens(
    private val oauth: JiraAtlassianOAuth,
    private val connections: JiraAtlassianConnections,
    private val now: () -> Instant,
) {
    /** The one Spring uses: the system clock. */
    @Autowired
    constructor(oauth: JiraAtlassianOAuth, connections: JiraAtlassianConnections) : this(oauth, connections, Instant::now)

    /** An organization's access token, the refresh token that is newest now, and the hashes of the chain it ends. */
    private class Held(
        val accessToken: String,
        val expiresAt: Instant,
        val refreshToken: String,
        val known: Set<String>,
    )

    /** The refresh tokens of a chain Atlassian refused, and what it said. */
    private class Refusal(
        val hashes: Set<String>,
        val error: String,
    )

    private val held = ConcurrentHashMap<UUID, Held>()
    private val refused = ConcurrentHashMap<UUID, Refusal>()

    /** The hashes of the refresh tokens of connections replaced or removed: a caller presenting one read its row before. */
    private val retired = ConcurrentHashMap<UUID, Set<String>>()
    private val locks = ConcurrentHashMap<UUID, ReentrantLock>()

    /** A live access token of organization [orgId]'s [connection]: the one held, or a refreshed one. */
    fun accessToken(
        orgId: UUID,
        connection: JiraAtlassianConnection,
    ): String {
        live(orgId, connection)?.let { return it }
        return exclusive(orgId) {
            val presented = hash(connection.refreshToken)
            if (presented in retired[orgId].orEmpty()) throw IntegrationException("Jira", CHANGED)
            refused[orgId]?.takeIf { presented in it.hashes }?.let { throw reconnect(it.error) }
            live(orgId, connection) ?: refresh(orgId, connection)
        }
    }

    /** Runs [block] as the only refresh, connect or disconnect of organization [orgId]'s connection at this moment. */
    fun <T> exclusive(
        orgId: UUID,
        block: () -> T,
    ): T = locks.computeIfAbsent(orgId) { ReentrantLock() }.withLock(block)

    /**
     * Keeps the tokens a new connection's exchange got, so its first calls need no refresh; the connection it replaces is
     * retired. Called with the connection's save, in [exclusive].
     */
    fun keep(
        orgId: UUID,
        tokens: AtlassianTokens,
        refreshToken: String,
    ) = exclusive(orgId) {
        retire(orgId)
        held[orgId] = Held(tokens.accessToken, expiry(tokens), refreshToken, setOf(hash(refreshToken)))
    }

    /** Forgets organization [orgId]'s tokens, its connection removed: a caller still holding it is refused. */
    fun forget(orgId: UUID) = exclusive(orgId) { retire(orgId) }

    private fun retire(orgId: UUID) {
        val gone = held.remove(orgId)?.known.orEmpty() + refused.remove(orgId)?.hashes.orEmpty()
        if (gone.isNotEmpty()) retired.merge(orgId, gone) { before, more -> before + more }
    }

    private fun live(
        orgId: UUID,
        connection: JiraAtlassianConnection,
    ): String? =
        held[orgId]
            ?.takeIf { hash(connection.refreshToken) in it.known && it.expiresAt.isAfter(now().plus(MARGIN)) }
            ?.accessToken

    private fun refresh(
        orgId: UUID,
        connection: JiraAtlassianConnection,
    ): String {
        val chain = held[orgId]?.takeIf { hash(connection.refreshToken) in it.known }
        val spent = chain?.refreshToken ?: connection.refreshToken
        val known = chain?.known.orEmpty() + hash(connection.refreshToken) + hash(spent)
        val tokens =
            try {
                oauth.refresh(spent)
            } catch (e: AtlassianRefused) {
                held.remove(orgId)
                refused[orgId] = Refusal(known, e.error)
                logger.warn { "Jira through Atlassian: organization $orgId's connection was refused - ${e.message}" }
                throw reconnect(e.error)
            }
        val newest = tokens.refreshToken ?: spent
        if (newest != spent && !saved(orgId, connection.withRefreshToken(newest), setOf(spent, connection.refreshToken))) {
            throw IntegrationException("Jira", CHANGED)
        }
        held[orgId] = Held(tokens.accessToken, expiry(tokens), newest, known + hash(newest))
        return tokens.accessToken
    }

    /**
     * Whether the rotated token was saved, or may still be used: false when the organization's row no longer holds the
     * connection refreshed. A save that failed is logged, and the token held all the same — the connection works until the
     * portal restarts, and is connected again then.
     */
    private fun saved(
        orgId: UUID,
        rotated: JiraAtlassianConnection,
        accepted: Set<String>,
    ): Boolean =
        try {
            connections.rotate(rotated, accepted)
        } catch (e: Exception) {
            logger.error(e) { "Jira through Atlassian: the rotated refresh token of organization $orgId was not saved" }
            true
        }

    private fun expiry(tokens: AtlassianTokens): Instant = now().plusSeconds(tokens.expiresInSeconds)

    /** No cause: the retries take an [IntegrationException] without one as final, and asking again changes nothing. */
    private fun reconnect(error: String) =
        IntegrationException(
            "Jira",
            "Atlassian no longer accepts this organization's Jira connection ($error) — a manager connects it again in " +
                "Organization settings → Connections → Jira",
        )

    private companion object {
        /** How long before its end a token is refreshed: no request starts on one about to lapse. */
        val MARGIN: Duration = Duration.ofSeconds(60)

        const val CHANGED = "The organization's Jira connection through Atlassian changed while this ran — try again"

        fun hash(token: String): String = MessageDigest.getInstance("SHA-256").digest(token.toByteArray()).joinToString("") { "%02x".format(it) }
    }
}
