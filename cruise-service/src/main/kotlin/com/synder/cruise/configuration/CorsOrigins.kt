package com.synder.cruise.configuration

import java.net.URI
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component

/**
 * The origins a browser may call the portal from — the one list the security filter, Spring MVC and the WebSocket endpoint
 * all read. The security filter answers every cross-origin request first (`/ws` included), so it must not keep a literal
 * list of its own: `CORS_ALLOWED_ORIGINS` would then reach only MVC and the WebSocket handshake, narrowing WebSocket
 * but never opening the API.
 *
 * The portal's own address (`FRONTEND_URL`) is always on the list; `CORS_ALLOWED_ORIGINS`, a comma list, adds others. A
 * browser on the portal's own address sends no cross-origin request at all, so the list matters to a front end served from
 * elsewhere — the dev server on `localhost:5173` included, which is `FRONTEND_URL`'s default.
 */
@Component
class CorsOrigins(
    @Value("\${app.cors.allowed-origins:}") configured: String,
    @Value("\${app.frontend-url:}") frontendUrl: String,
) {
    /** Configured origins first, then the portal's own; each once, without a trailing slash. */
    val list: List<String> =
        (
            configured.split(',').map { it.trim().trimEnd('/') }.filter { it.isNotEmpty() } +
                listOfNotNull(originOf(frontendUrl))
        ).distinct()

    companion object {
        /** `scheme://host[:port]` of [url]; null for a blank address or one that names no scheme and host. */
        fun originOf(url: String): String? {
            val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return null
            val scheme = uri.scheme ?: return null
            val host = uri.host ?: return null
            return if (uri.port == -1) "$scheme://$host" else "$scheme://$host:${uri.port}"
        }
    }
}
