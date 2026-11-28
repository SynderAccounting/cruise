package com.synder.cruise.security

import com.synder.cruise.security.jwt.JwtTokenProvider
import com.synder.cruise.security.repository.UserRepository

/**
 * The credentials version [email]'s account is at now — an account starts at a random one — or 0 for an address
 * with no account: the version a sign-in's tokens carry.
 */
internal fun UserRepository.credentialsVersionOf(email: String): Int = findByEmail(email)?.credentialsVersion ?: 0

/** An access token of [email]'s as a sign-in makes it now: at their account's credentials version ([credentialsVersionOf]). */
internal fun JwtTokenProvider.accessTokenOf(
    email: String,
    users: UserRepository,
): String = generateAccessToken(email, users.credentialsVersionOf(email))

/** A refresh token of [email]'s as a sign-in makes it now, as [accessTokenOf] makes an access token. */
internal fun JwtTokenProvider.refreshTokenOf(
    email: String,
    users: UserRepository,
): String = generateRefreshToken(email, users.credentialsVersionOf(email))
