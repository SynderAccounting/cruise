package com.synder.cruise.security

import com.synder.cruise.security.jwt.JwtTokenProvider
import com.synder.cruise.security.service.RefreshSessionsService
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

/** Refresh sessions for a test with no database: each refresh token is [jwt]'s own, and no session is recorded. */
fun unrecordedSessions(jwt: JwtTokenProvider): RefreshSessionsService {
    val sessions = mock(RefreshSessionsService::class.java)
    `when`(sessions.signIn(anyString(), anyInt())).thenAnswer { jwt.generateRefreshToken(it.getArgument(0), it.getArgument(1)) }
    `when`(sessions.rotate(anyString(), anyString(), anyInt())).thenAnswer { jwt.generateRefreshToken(it.getArgument(1), it.getArgument(2)) }
    return sessions
}
