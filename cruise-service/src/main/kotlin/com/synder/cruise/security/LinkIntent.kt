package com.synder.cruise.security

import com.synder.cruise.security.domain.SignInProvider
import java.util.UUID

/** A signed-in person's request to link [provider] from My Profile: whose account, at which credentials version. */
data class LinkIntent(
    val userId: UUID,
    val provider: SignInProvider,
    val credentialsVersion: Int,
)
