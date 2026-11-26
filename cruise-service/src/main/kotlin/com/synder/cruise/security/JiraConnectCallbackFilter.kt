package com.synder.cruise.security

import com.synder.cruise.integration.jira.atlassian.JiraAtlassianConnect
import com.synder.cruise.tenancy.repository.OrganizationRepository
import org.springframework.beans.factory.ObjectProvider
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component

/**
 * Atlassian's return from Connect with Atlassian, on the callback the sign-in shares with it: a request whose
 * `state` is a connection's (`jira-connect.…`) goes on to the starting organization's settings → Connections with the state
 * and the code — or Atlassian's error. The page completes the connection as its signed-in manager
 * ([JiraAtlassianConnect.complete]).
 */
@Component
class JiraConnectCallbackFilter(
    frontendUrl: String,
    organizationSlug: (String) -> String? = { null },
) : ConnectCallbackFilter(
        frontendUrl,
        callbackPath = "/login/oauth2/code/atlassian",
        statePrefix = JiraAtlassianConnect.STATE_PREFIX,
        tab = "connections",
        parameter = "jira",
        service = "Atlassian",
        organizationSlug = organizationSlug,
    ) {
    /**
     * The one Spring uses: the organization is the one the connection was started for. The connection is asked lazily —
     * the security chain is built before it.
     */
    @Autowired
    constructor(
        @Value("\${app.frontend-url:}") frontendUrl: String,
        connect: ObjectProvider<JiraAtlassianConnect>,
        organizations: OrganizationRepository,
    ) : this(frontendUrl, { state -> slugOf(organizations, connect.getObject().organizationOf(state)) })
}
