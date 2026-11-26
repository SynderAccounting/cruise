package com.synder.cruise.delivery.github.webhook

/** A started connection: where to send the browser, and the nonce its cookie keeps for the completion. */
class GitHubAppConnectStart(
    val authorizeUrl: String,
    val nonce: String,
)
