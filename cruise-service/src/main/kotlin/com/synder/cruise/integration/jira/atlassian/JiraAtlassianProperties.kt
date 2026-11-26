package com.synder.cruise.integration.jira.atlassian

import org.springframework.boot.context.properties.ConfigurationProperties

/**
 * Jira through Atlassian, `cruise.jira-atlassian`: the scopes the connection asks for, where the sites a token
 * reaches are listed ([resourcesUri]), and the base of a site's Jira API, which its cloud id completes ([apiBaseUri]).
 */
@ConfigurationProperties("cruise.jira-atlassian")
data class JiraAtlassianProperties(
    val scopes: String = "",
    val resourcesUri: String = "",
    val apiBaseUri: String = "",
)
