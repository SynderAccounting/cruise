package com.synder.cruise.delivery.github.webhook

import org.springframework.boot.context.properties.ConfigurationProperties

/** Connect the GitHub App, `cruise.github-app`: where a user token lists the app's installations it reaches. */
@ConfigurationProperties("cruise.github-app")
data class GitHubAppProperties(
    val installationsUri: String = "",
)
