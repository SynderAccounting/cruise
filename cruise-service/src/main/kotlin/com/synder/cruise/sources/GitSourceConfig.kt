package com.synder.cruise.sources

import com.fasterxml.jackson.databind.ObjectMapper

/**
 * Where the portal talks to its git host, and the addresses repositories are cloned from. The token is an integration
 * setting of its own (`GITHUB_TOKEN`), the organisation a delivery setting.
 */
data class GitSourceConfig(
    /** The REST API, e.g. `https://api.github.com`. */
    val apiUrl: String,
    val graphqlUrl: String,
    /** The portal's own clones, over http(s) with its token: `{org}` and `{repo}` are filled in. */
    val cloneUrl: String,
    /** What an external agent's work order names; the agent clones with its own credentials, so ssh is fine. */
    val agentCloneUrl: String,
    val retry: RetryPolicy,
) {
    fun cloneUrlOf(
        org: String,
        repo: String,
    ): String = expand(cloneUrl, org, repo)

    fun agentCloneUrlOf(
        org: String,
        repo: String,
    ): String = expand(agentCloneUrl, org, repo)

    internal fun toJson(): Map<String, Any> =
        linkedMapOf(
            "apiUrl" to apiUrl,
            "graphqlUrl" to graphqlUrl,
            "cloneUrl" to cloneUrl,
            "agentCloneUrl" to agentCloneUrl,
            "retry" to retry.toJson(),
        )

    internal companion object {
        private val PLACEHOLDERS = setOf("org", "repo")
        private val HTTP_URL = Regex("""^https?://[^/\s]+/\S*$""")

        /** A user — and maybe a password — before the host. */
        private val WITH_CREDENTIALS = Regex("""^[a-zA-Z][a-zA-Z0-9+.-]*://[^/@\s]+@""")

        fun parse(
            json: String,
            mapper: ObjectMapper,
        ): GitSourceConfig =
            ConfigReader.read(SourceSettingKeys.GIT, json, mapper) {
                val cloneUrl = template("cloneUrl", PLACEHOLDERS)
                if (cloneUrl.isNotEmpty() && !HTTP_URL.matches(cloneUrl)) {
                    problem("cloneUrl", "must be an http(s) URL: the portal clones over https with its token")
                }
                // A token in the address would be written into every clone's configuration, where git takes it before the one
                // the portal hands it — and keeps it after the token is replaced.
                if (WITH_CREDENTIALS.containsMatchIn(cloneUrl)) {
                    problem("cloneUrl", "must hold no user or password: the portal hands git its token itself")
                }
                GitSourceConfig(
                    apiUrl = url("apiUrl"),
                    graphqlUrl = url("graphqlUrl"),
                    cloneUrl = cloneUrl,
                    agentCloneUrl = template("agentCloneUrl", PLACEHOLDERS),
                    retry = obj("retry") { RetryPolicy.read(this) },
                )
            }

        private fun expand(
            template: String,
            org: String,
            repo: String,
        ): String = template.replace("{org}", org).replace("{repo}", repo)
    }
}
