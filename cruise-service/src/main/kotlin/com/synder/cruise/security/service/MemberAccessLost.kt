package com.synder.cruise.security.service

/**
 * Published with a change that may have cut [email]'s person off — a project taken away, MANAGER dropped, the account
 * disabled or deleted, the person removed from the organization or leaving it — or that changed their credentials: a
 * reset, a confirmation link's password, the Google take-over. Inside the change's transaction, listeners act once it
 * commits, never for one rolled back; published after a change that committed by itself (the Google take-over's), at once.
 * It names the person, not an organization: their live sessions close in every organization of theirs, and a client
 * connects again where it still has access — cheap, and never one session too few.
 */
data class MemberAccessLost(
    val email: String,
)
