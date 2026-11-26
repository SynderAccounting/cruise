package com.synder.cruise.security.jwt

/**
 * A change of an account's credentials ends the portal's tokens made before it: a password
 * reset, or a confirmation link that sets a password, signs out every other session; a Google sign-in taking over an
 * account someone else gave a password signs that someone out; and the tokens of an account that was disabled stay ended
 * once it is enabled again. Each change adds one to the account's credentials version, in the same statement as the change
 * itself, and every token carries the version it was made at (its `cv` claim): it stands only while that is still the
 * account's. A token made from the account as it was before a change — in the change's second, or while the change's
 * transaction was still open — carries the old version, and ends with the rest. A token that carries none, made before the
 * version existed, counts as version 0: it stands until the account's first change. An account made since starts at a
 * random positive version, so one made again at a deleted account's address takes none of its tokens.
 */
object CredentialsVersion {
    /** Whether a token made at [tokenVersion] (null: it carries none) still stands for an account at [accountVersion]. */
    fun stands(
        tokenVersion: Int?,
        accountVersion: Int,
    ): Boolean = (tokenVersion ?: 0) == accountVersion
}
