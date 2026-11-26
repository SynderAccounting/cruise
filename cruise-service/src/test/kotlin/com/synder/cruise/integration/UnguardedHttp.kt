package com.synder.cruise.integration

import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.integration.jira.atlassian.JiraAtlassianAccess
import org.mockito.Mockito.mock

/** An [IntegrationHttp] for a test that stands in a local server: its address policy lets every address through. */
fun unguardedHttp(settings: DeliverySettingsResolver? = null): IntegrationHttp = IntegrationHttp(settings, mock(OutboundAddressPolicy::class.java))

/** No Jira connected through Atlassian: a client built by hand reaches the site with the token. */
fun noAtlassian(): JiraAtlassianAccess = mock(JiraAtlassianAccess::class.java)
