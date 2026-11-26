package com.synder.cruise.integration.jira.atlassian

/** A started connection: where to send the browser, and the nonce its cookie keeps for the completion. */
class JiraConnectStart(
    val authorizeUrl: String,
    val nonce: String,
)
