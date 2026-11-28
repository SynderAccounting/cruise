package com.synder.cruise.security

import com.synder.cruise.delivery.github.webhook.GitHubAppConnect
import com.synder.cruise.tenancy.repository.OrganizationRepository
import org.springframework.beans.factory.ObjectProvider
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component

/**
 * GitHub's return from Connect the GitHub App, on the callback GitHub's sign-in shares with it: a request whose
 * `state` is a connection's (`github-app.…`) goes on to the starting organization's settings → GitHub with the state and
 * the code — or GitHub's error. The page completes the connection as its signed-in manager ([GitHubAppConnect.complete]).
 */
@Component
class GitHubAppCallbackFilter(
    frontendUrl: String,
    organizationSlug: (String) -> String? = { null },
) : ConnectCallbackFilter(
        frontendUrl,
        callbackPath = "/login/oauth2/code/github",
        statePrefix = GitHubAppConnect.STATE_PREFIX,
        tab = "c-github",
        parameter = "github-app",
        service = "GitHub",
        organizationSlug = organizationSlug,
    ) {
    /**
     * The one Spring uses: the organization is the one the connection was started for. The connection is asked lazily —
     * the security chain is built before it.
     */
    @Autowired
    constructor(
        @Value("\${app.frontend-url:}") frontendUrl: String,
        connect: ObjectProvider<GitHubAppConnect>,
        organizations: OrganizationRepository,
    ) : this(frontendUrl, { state -> slugOf(organizations, connect.getObject().organizationOf(state)) })
}
