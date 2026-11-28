package com.synder.cruise.security.jwt

/**
 * What an authentication made from an access token remembers of it: the credentials version it was made at
 * ([CredentialsVersion]); null for none.
 */
data class AccessTokenDetails(
    val credentialsVersion: Int?,
)
