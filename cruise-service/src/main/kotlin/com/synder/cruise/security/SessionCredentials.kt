package com.synder.cruise.security

import com.synder.cruise.security.service.PortalUserDetails
import jakarta.servlet.http.HttpServletRequest
import org.springframework.security.core.userdetails.UserDetails

/**
 * The credentials version a browser's session was signed in at, kept in its HTTP session when a
 * Google sign-in succeeds. The session stands only while that version is still its account's: a change of credentials — a
 * reset, a confirmation link's password, the Google take-over, a disable — ends the
 * session too, as it ends the portal's tokens. A session that recorded none stands for nobody.
 */
object SessionCredentials {
    /** The HTTP session's attribute holding the version. */
    const val ATTRIBUTE = "cruise.credentials-version"

    /** Records [version] in [request]'s session, when it has one. */
    fun record(
        request: HttpServletRequest,
        version: Int,
    ) {
        request.getSession(false)?.setAttribute(ATTRIBUTE, version)
    }

    /** Whether [request]'s session was signed in at the credentials version [user]'s account is at now. */
    fun stand(
        request: HttpServletRequest,
        user: UserDetails,
    ): Boolean {
        val recorded = request.getSession(false)?.getAttribute(ATTRIBUTE) as? Int ?: return false
        return recorded == ((user as? PortalUserDetails)?.credentialsVersion ?: 0)
    }
}
