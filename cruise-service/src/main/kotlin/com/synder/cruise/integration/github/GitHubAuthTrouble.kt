package com.synder.cruise.integration.github

import com.fasterxml.jackson.databind.ObjectMapper
import org.springframework.web.client.RestClientResponseException

/**
 * Telling "this token cannot do that" apart from "the call failed", and saying it in a sentence an operator
 * can act on.
 *
 * GitHub answers **404** for anything a token cannot see — a private repository is hidden rather than
 * admitted to exist — so a perfectly valid pull-request read under the wrong token comes back as
 * `Not Found`, which reads as "no such PR" and sends people looking in the wrong place. `401` means the
 * token itself is dead, `403` means the repository is visible but the token is blocked from it (SAML SSO,
 * an organization policy on personal access tokens). All three are one problem for whoever has to fix it,
 * and none of them say so on their own.
 */
object GitHubAuthTrouble {
    /**
     * Where the portal's own token in force comes from — the project's settings, its organization's, the platform's — for the
     * current tenant ([com.synder.cruise.integration.github.PortalTokenPlaces] answers it); unset, or null for a call with no
     * tenant, and the sentences name no place.
     */
    @Volatile
    var portalTokenPlace: (() -> PortalTokenPlace?)? = null

    /** The place of the portal's token: [source] ends "The portal's GitHub token …", [fix] ends "Fix it …". */
    data class PortalTokenPlace(
        val source: String,
        val fix: String,
    )

    private fun place(): PortalTokenPlace? = runCatching { portalTokenPlace?.invoke() }.getOrNull()

    /** GitHub's HTTP status behind [error], however deeply it is wrapped, or null when it never got one. */
    fun statusOf(error: Throwable): Int? =
        generateSequence(error) { it.cause }
            .take(MAX_CAUSE_DEPTH)
            .filterIsInstance<RestClientResponseException>()
            .firstOrNull()
            ?.statusCode
            ?.value()

    /**
     * What GitHub said when it refused the call behind [error], in its own words and short: the `errors` of its answer when
     * it lists any, else its `message`; null when it never answered or said nothing readable.
     */
    fun answerOf(error: Throwable): String? {
        val body =
            generateSequence(error) { it.cause }
                .take(MAX_CAUSE_DEPTH)
                .filterIsInstance<RestClientResponseException>()
                .firstOrNull()
                ?.responseBodyAsString
                ?.takeIf { it.isNotBlank() } ?: return null
        val tree = runCatching { ObjectMapper().readTree(body) }.getOrNull() ?: return body.trim().take(MAX_EVIDENCE)
        val errors =
            tree
                .path("errors")
                .mapNotNull { node -> (if (node.isTextual) node.asText() else node.path("message").asText()).takeIf { it.isNotBlank() } }
        val said = errors.joinToString("; ").ifBlank { tree.path("message").asText() }
        return said.trim().takeIf { it.isNotEmpty() }?.take(MAX_EVIDENCE)
    }

    /** The statuses that mean "the token", not "the request". */
    fun isCredentialStatus(status: Int): Boolean = status == 401 || status == 403 || status == 404

    /**
     * Why a call on [org]/[repo] failed on credentials, in one sentence — null when it failed for any other
     * reason (a 5xx, a timeout, a 422 from a request that was simply wrong), which the caller should then
     * report as it always did.
     *
     * [tokenOwner] is whose token was in force, or null for the portal's own.
     */
    fun explain(
        error: Throwable,
        org: String,
        repo: String,
        tokenOwner: String?,
    ): String? {
        val status = statusOf(error)?.takeIf { isCredentialStatus(it) } ?: return null
        return "${whose(tokenOwner)} ${meaning(status, "$org/$repo")} ${fixHint(tokenOwner)}"
    }

    /** The same sentence for a failure that surfaced as `git`/`gh` output rather than as an exception. */
    fun explainOutput(
        evidence: String,
        repo: String,
        tokenOwner: String?,
    ): String = "${whose(tokenOwner)} could not finish the GitHub work in $repo — GitHub said: \"$evidence\". ${fixHint(tokenOwner)}"

    /** What [status] means for [target], as the middle of a sentence. */
    fun meaning(
        status: Int,
        target: String,
    ): String =
        when (status) {
            401 -> "is not a valid GitHub token any more (401 Bad credentials on $target)."
            403 -> "is blocked from $target (403) — usually SAML SSO authorization, or an organization policy on personal access tokens."
            404 ->
                "cannot see $target: GitHub answers 404 for anything a token has no access to, so this is not " +
                    "proof the pull request or repository is gone."
            else -> "could not read $target (GitHub answered $status)."
        }

    /**
     * Why the portal's own token failed GitHub's connection check, in one sentence that says what to do. A dead token is
     * the common one — revoked, expired, or regenerated on GitHub, which ends the value saved here although the token keeps
     * its name there. [error] is what the call threw; with no answer from GitHub at all it says that, and no address.
     */
    fun atConnectionCheck(error: Throwable): String {
        val said = answerOf(error)?.let { ": $it" }.orEmpty()
        return when (val status = statusOf(error)) {
            null -> "GitHub did not answer: Cruise could not reach it, or it took too long. Test the connection again in a minute."
            401 ->
                "GitHub refused the token (401$said): it was revoked, has expired, or was regenerated on GitHub, which ends the " +
                    "value saved here. Save a new token. ${fixHint(null)}"
            403 ->
                "GitHub blocked the call (403$said): the token is known but may not be used — its organization's SSO or its " +
                    "policy on personal access tokens, or a rate limit. ${fixHint(null)}"
            else -> "GitHub answered $status$said."
        }
    }

    /** No portal token at all: nothing to check GitHub with. */
    const val NO_PORTAL_TOKEN =
        "No GitHub token is set: save one in Organization settings → GitHub, or in the project's settings where it overrides it."

    /** Whose token it was, as the start of a sentence: a person's, or the portal's — named by where it is saved when known. */
    fun whose(tokenOwner: String?): String =
        tokenOwner?.let { "The GitHub token of $it" } ?: place()?.let { "The portal's GitHub token ${it.source}" } ?: "The portal's own GitHub token"

    /** Where to go and fix it. */
    fun fixHint(tokenOwner: String?): String =
        if (tokenOwner != null) {
            "$tokenOwner has to fix it in My profile → GitHub tokens, for this project (a classic PAT needs the `repo` scope; a " +
                "fine-grained one needs the organization as its resource owner with that repository selected, and the account " +
                "itself needs access to it) — or hand the task to somebody whose token has access."
        } else {
            place()?.let { "Fix it ${it.fix}." }
                ?: "Fix the portal token (GITHUB_TOKEN) in Organization settings → GitHub, or in the project's settings where it overrides it."
        }

    /**
     * The first unambiguous credential failure in `git`/`gh` output, verbatim, or null.
     *
     * Only signatures that cannot mean anything else: an agent log is full of the words "403" and "denied"
     * in perfectly healthy runs, and a false positive here fails a phase that did nothing wrong.
     */
    fun inOutput(output: String): String? = firstMatch(output, STRONG)

    /**
     * The first `Not Found` in [output], or null.
     *
     * A 404 only *suggests* a token problem — reading something that genuinely is not there answers the
     * same way — so this is for callers that already know the operation should have succeeded (an IMPLEMENT
     * phase that ended with no pull request, say).
     */
    fun notFoundInOutput(output: String): String? = firstMatch(output, NOT_FOUND)

    private fun firstMatch(
        output: String,
        patterns: List<Regex>,
    ): String? {
        if (output.isBlank()) return null
        for (line in output.lineSequence()) {
            if (patterns.any { it.containsMatchIn(line) }) return line.trim().take(MAX_EVIDENCE)
        }
        return null
    }

    private const val MAX_CAUSE_DEPTH = 5
    private const val MAX_EVIDENCE = 300

    private val STRONG =
        listOf(
            Regex("Bad credentials", RegexOption.IGNORE_CASE),
            Regex("Resource not accessible by personal access token", RegexOption.IGNORE_CASE),
            Regex("Resource protected by organization SAML enforcement", RegexOption.IGNORE_CASE),
            Regex("remote: Permission to .+ denied", RegexOption.IGNORE_CASE),
            Regex("remote: Write access to repository not granted", RegexOption.IGNORE_CASE),
            Regex("remote: Repository not found", RegexOption.IGNORE_CASE),
            Regex("fatal: Authentication failed", RegexOption.IGNORE_CASE),
            Regex("Invalid username or (password|token)", RegexOption.IGNORE_CASE),
            Regex("could not read Username for", RegexOption.IGNORE_CASE),
            Regex("The requested URL returned error: 40[13]"),
            // `gh`'s own error line, not a bare status: an agent that edits a file mentioning "HTTP 403"
            // prints those characters too, and a phase must never fail for what it merely wrote down.
            Regex("gh:.*\\(HTTP 40[13]\\)"),
            Regex("HTTP 40[13]: Resource not accessible", RegexOption.IGNORE_CASE),
        )

    private val NOT_FOUND =
        listOf(
            Regex("gh: Not Found", RegexOption.IGNORE_CASE),
            Regex("gh:.*\\(HTTP 404\\)"),
            Regex("HTTP 404: Not Found"),
            Regex("The requested URL returned error: 404"),
        )
}
