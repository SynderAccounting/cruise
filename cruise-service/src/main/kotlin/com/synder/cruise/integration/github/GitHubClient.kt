package com.synder.cruise.integration.github

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.integration.ConnectionCheckFailed
import com.synder.cruise.integration.CredentialResolver
import com.synder.cruise.integration.GitHubApiException
import com.synder.cruise.integration.IntegrationException
import com.synder.cruise.integration.IntegrationHttp
import com.synder.cruise.integration.IntegrationKeys
import com.synder.cruise.integration.OrganizationCircuitBreakers
import com.synder.cruise.integration.OutboundAddressRefused
import com.synder.cruise.integration.RetryHelper
import com.synder.cruise.integration.SameServer
import com.synder.cruise.sources.SourceSettings
import java.net.URI
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import mu.KotlinLogging
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpMethod
import org.springframework.http.MediaType
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClient
import org.springframework.web.client.RestClientResponseException
import org.springframework.web.util.UriUtils

private val logger = KotlinLogging.logger {}

@Component
class GitHubClient(
    private val credentialResolver: CredentialResolver,
    private val objectMapper: ObjectMapper,
    private val http: IntegrationHttp,
    private val sources: SourceSettings,
    /** The circuit breakers of the organizations' GitHub; a client a test builds by hand has its own. */
    private val breakers: OrganizationCircuitBreakers = OrganizationCircuitBreakers.ofDefaults(),
) {
    /** One client per REST address. The address is `sources.git`'s: an edit holds from the next call, no restart. */
    private val apiClients = ConcurrentHashMap<String, RestClient>()

    /**
     * Time-limited ([IntegrationHttp]): a GitHub that takes the connection and never answers fails the call, not the thread.
     * Follows GitHub's redirects for a renamed or moved repository, on the API's own host only ([GitHubRedirects]).
     */
    private val restClient: RestClient
        get() =
            apiClients.computeIfAbsent(sources.git().apiUrl) { apiUrl ->
                http
                    .restClient()
                    .baseUrl(apiUrl)
                    .requestInterceptor(GitHubRedirects(::moved))
                    .build()
            }

    /** The repositories GitHub has answered with a redirect, each said once: the name in Settings still points at the old one. */
    private val movedRepositories = ConcurrentHashMap.newKeySet<String>()

    private fun moved(
        from: URI,
        to: URI,
    ) {
        val repository = REPOSITORY_PATH.find(from.path)?.value ?: from.path
        if (movedRepositories.add(repository)) {
            logger.warn {
                "GitHub moved $repository (now ${to.path}): the repository was renamed or transferred — calls follow it, " +
                    "but its name in Settings → Target repos and on the tasks still says the old one"
            }
        }
    }

    private fun token(): String = credentialResolver.resolve(IntegrationKeys.GITHUB_TOKEN)

    private fun authHeaders(): (HttpHeaders) -> Unit =
        { headers ->
            headers.setBearerAuth(token())
            headers.accept = listOf(MediaType.parseMediaType("application/vnd.github+json"))
        }

    // --- Pull Requests ---

    fun listOpenPrs(
        org: String,
        repo: String,
    ): List<GitHubPr> =
        guarded("listOpenPrs") {
            val nodes = getList("/repos/$org/$repo/pulls?state=open&per_page=100")
            nodes.map { it.toPr() }
        }

    fun getPr(
        org: String,
        repo: String,
        number: Int,
    ): GitHubPr =
        retry("getPr") {
            val node = get("/repos/$org/$repo/pulls/$number")
            node.toPr()
        }

    /** The GitHub account [login] names — its numeric id, which no rename changes — or null when GitHub has none. */
    fun accountOf(login: String): GitHubAccount? =
        try {
            retry("accountOf") {
                val node = get("/users/$login")
                node["login"]?.asText()?.takeIf { it.isNotBlank() }?.let {
                    GitHubAccount(
                        login = it,
                        id = node["id"]?.asLong(),
                        name = null,
                        email = null,
                    )
                }
            }
        } catch (e: Exception) {
            logger.warn { "GitHub has no account $login that Cruise can read: ${e.message}" }
            null
        }

    fun createPr(
        org: String,
        repo: String,
        title: String,
        head: String,
        base: String,
        body: String = "",
    ): GitHubPr =
        retry("createPr") {
            val node =
                post(
                    "/repos/$org/$repo/pulls",
                    mapOf(
                        "title" to title,
                        "head" to head,
                        "base" to base,
                        "body" to body,
                    ),
                )
            node.toPr()
        }

    fun closePr(
        org: String,
        repo: String,
        number: Int,
    ) = retry("closePr") {
        patch("/repos/$org/$repo/pulls/$number", mapOf("state" to "closed"))
    }

    fun deleteBranch(
        org: String,
        repo: String,
        branch: String,
    ) = retry("deleteBranch") {
        delete("/repos/$org/$repo/git/refs/heads/$branch")
    }

    fun updatePr(
        org: String,
        repo: String,
        number: Int,
        title: String? = null,
        base: String? = null,
        assignees: List<String>? = null,
        /**
         * When true, the [assignees] list becomes the exact set on the PR (previous assignees
         * are removed). When false, [assignees] are only added on top of existing ones — this
         * is GitHub's default `POST .../assignees` semantics.
         */
        replaceAssignees: Boolean = false,
    ) {
        retry("updatePr") {
            val fields = mutableMapOf<String, Any>()
            if (title != null) fields["title"] = title
            if (base != null) fields["base"] = base
            if (fields.isNotEmpty()) {
                patch("/repos/$org/$repo/pulls/$number", fields)
            }
            if (assignees != null) {
                if (replaceAssignees) {
                    // PATCH on the issue endpoint replaces the assignees set exactly.
                    patch("/repos/$org/$repo/issues/$number", mapOf("assignees" to assignees))
                } else {
                    // POST adds the listed assignees without removing existing ones.
                    post("/repos/$org/$repo/issues/$number/assignees", mapOf("assignees" to assignees))
                }
            }
        }
    }

    /** [mergeOrRefuse], answering false where GitHub will not merge it now (405 not mergeable, 409 the head moved). */
    fun mergePr(
        org: String,
        repo: String,
        number: Int,
        mergeMethod: MergeMethod,
        commitTitle: String? = null,
    ): Boolean =
        try {
            mergeOrRefuse(org, repo, number, mergeMethod, commitTitle)
            true
        } catch (e: GitHubApiException) {
            val status = GitHubAuthTrouble.statusOf(e)
            if (status != 405 && status != 409) throw e
            logger.warn { "Cannot merge PR #$number in $repo: ${GitHubAuthTrouble.answerOf(e) ?: status}" }
            false
        }

    /**
     * Merges pull request [number] with [mergeMethod] under the token in force. A refusal is a [GitHubApiException] carrying
     * GitHub's status and answer ([GitHubAuthTrouble.answerOf] reads its reason); a 4xx is not repeated.
     */
    fun mergeOrRefuse(
        org: String,
        repo: String,
        number: Int,
        mergeMethod: MergeMethod,
        commitTitle: String? = null,
    ) {
        retry("mergePr") {
            val body = mutableMapOf<String, Any>("merge_method" to mergeMethod.value)
            if (commitTitle != null) body["commit_title"] = commitTitle
            put("/repos/$org/$repo/pulls/$number/merge", body)
        }
    }

    fun getPrReviews(
        org: String,
        repo: String,
        number: Int,
    ): List<GitHubReview> =
        retry("getPrReviews") {
            // Every page: the approvals are the newest rows, so a first-page-only read undercounts them.
            val nodes = getAllPages("/repos/$org/$repo/pulls/$number/reviews")
            nodes.map { GitHubReview(state = it["state"].asText(), user = it["user"]["login"].asText()) }
        }

    /** Logins of users currently *requested* as reviewers on the PR (requested but not yet acted). */
    fun getRequestedReviewers(
        org: String,
        repo: String,
        number: Int,
    ): List<String> =
        retry("getRequestedReviewers") {
            val node = get("/repos/$org/$repo/pulls/$number/requested_reviewers")
            (node["users"] ?: emptyList<JsonNode>()).mapNotNull { it["login"]?.asText() }
        }

    /**
     * Overall CI state of [ref] (a branch name or SHA), combining legacy commit statuses
     * (CircleCI etc.) and check-runs (GitHub Actions etc.). FAILURE > PENDING > SUCCESS > NONE.
     */
    fun getCiState(
        org: String,
        repo: String,
        ref: String,
    ): CiState =
        retry("getCiState") {
            val statusNode = get("/repos/$org/$repo/commits/$ref/status")
            val combined = statusNode["state"]?.asText() ?: ""
            val statusCount = statusNode["statuses"]?.size() ?: 0
            val checksNode = get("/repos/$org/$repo/commits/$ref/check-runs")
            val conclusions =
                (checksNode["check_runs"] ?: emptyList<JsonNode>()).map {
                    if (it["status"]?.asText() != "completed") "pending" else (it["conclusion"]?.asText() ?: "")
                }
            deriveCiState(combined, statusCount, conclusions)
        }

    /**
     * How many of the pull request's review threads nobody has resolved — the "unresolved conversations" GitHub's
     * merge box counts, outdated and bot-authored ones included. Only the GraphQL API knows whether a thread is
     * resolved, which makes this the client's first GraphQL read; it goes out with the same token as every REST call.
     */
    fun countUnresolvedReviewThreads(
        org: String,
        repo: String,
        number: Int,
    ): Int =
        retry("countUnresolvedReviewThreads") {
            var unresolved = 0
            var cursor: String? = null
            var pages = 0
            do {
                val variables = mapOf("owner" to org, "repo" to repo, "number" to number, "cursor" to cursor)
                val page =
                    unresolvedThreadsPage(post(sources.git().graphqlUrl, mapOf("query" to REVIEW_THREADS_QUERY, "variables" to variables)))
                unresolved += page.unresolved
                cursor = page.nextCursor
                pages++
            } while (cursor != null && pages < MAX_PAGES)
            if (cursor != null) {
                // Never a silent cap: past it the count is a lower bound, and whoever reads it must be able to find out.
                logger.warn { "Review threads of $org/$repo#$number stopped after $MAX_PAGES pages — later threads unread" }
            }
            unresolved
        }

    /**
     * Who currently approves this pull request. The gate needs the logins and not only how many there are:
     * bot reviewers approve like people do, and only a configured list can tell the two apart.
     */
    fun approvalLogins(
        org: String,
        repo: String,
        number: Int,
    ): List<String> = approvedLogins(getPrReviews(org, repo, number))

    /** Logins whose latest review is CHANGES_REQUESTED (a later APPROVED/DISMISSED clears it). */
    fun changeRequestReviewers(
        org: String,
        repo: String,
        number: Int,
    ): List<String> = changeRequestedLogins(getPrReviews(org, repo, number))

    /**
     * The reviews of pull request [number] and the comments on its code, each with its author, whether GitHub calls that
     * account a bot, and what it wrote. The conversation is left out: a bot posts there by itself as soon as a pull request
     * opens (a reviewer suggestion), and that is nobody reviewing.
     */
    fun reviewActivity(
        org: String,
        repo: String,
        number: Int,
    ): List<GitHubActivity> =
        retry("reviewActivity") {
            (getAllPages("/repos/$org/$repo/pulls/$number/reviews") + getAllPages("/repos/$org/$repo/pulls/$number/comments")).map {
                GitHubActivity(
                    login = it["user"]?.get("login")?.asText().orEmpty(),
                    bot = it["user"]?.get("type")?.asText() == "Bot",
                    body = it["body"]?.takeUnless { body -> body.isNull }?.asText().orEmpty(),
                )
            }
        }

    /**
     * Get ALL comments of a pull request from its three sources, oldest first:
     * 1. Inline code comments (/pulls/{n}/comments)
     * 2. Review body comments (/pulls/{n}/reviews — the summary text)
     * 3. The conversation (/issues/{n}/comments) — what people write under the pull request rather than on its code
     *
     * The monitors know what they handled by id, but a pull request with no ids kept yet takes the first
     * reviewCommentsHandled of this list as handled: a source added here, or another order, shifts that seed on every
     * pull request not read since the ids began.
     */
    fun getPrReviewComments(
        org: String,
        repo: String,
        number: Int,
    ): List<GitHubReviewComment> =
        retry("getPrReviewComments") {
            val result = mutableListOf<GitHubReviewComment>()

            // Inline code comments
            // Every page here too: a pull request with no ids kept yet is seeded from the first so many of this list,
            // and a truncated list would seed the wrong comments.
            val inlineNodes = getAllPages("/repos/$org/$repo/pulls/$number/comments?sort=created&direction=asc")
            for (node in inlineNodes) {
                result.add(inlineCommentOf(node))
            }

            // Review body comments (the summary text from each review submission)
            val reviewNodes = getAllPages("/repos/$org/$repo/pulls/$number/reviews")
            for (node in reviewNodes) {
                val body = node["body"]?.asText()
                if (!body.isNullOrBlank()) {
                    result.add(
                        GitHubReviewComment(
                            id = node["id"].asLong(),
                            user = node["user"]["login"].asText(),
                            body = body,
                            path = null,
                            createdAt = node["submitted_at"]?.asText() ?: "",
                        ),
                    )
                }
            }

            // The conversation: no file, no thread — like a review summary, answered there with an @-mention.
            getAllPages("/repos/$org/$repo/issues/$number/comments").mapTo(result) { conversationCommentOf(it) }

            result.sortedBy { it.createdAt }
        }

    /**
     * Replies in an inline thread. [threadId] has to be the thread's FIRST comment: GitHub takes no reply to a reply.
     * Not retried — a POST repeated after a lost answer would post twice.
     */
    fun replyToReviewComment(
        org: String,
        repo: String,
        number: Int,
        threadId: Long,
        body: String,
    ) {
        post("/repos/$org/$repo/pulls/$number/comments/$threadId/replies", mapOf("body" to body))
    }

    /** Comments in the pull request's conversation. Not retried — a POST repeated after a lost answer would post twice. */
    fun commentOnPullRequest(
        org: String,
        repo: String,
        number: Int,
        body: String,
    ) {
        post("/repos/$org/$repo/issues/$number/comments", mapOf("body" to body))
    }

    /**
     * The open issues of [org]/[repo] — those carrying [label] when one is given — every page: what the project's
     * GitHub intake takes. The listing returns pull requests too; they are left out ([issueOf]).
     */
    fun listOpenIssues(
        org: String,
        repo: String,
        label: String?,
    ): List<GitHubIssue> =
        retry("listOpenIssues") {
            val labels = label?.let { "&labels=" + UriUtils.encodeQueryParam(it, StandardCharsets.UTF_8) }.orEmpty()
            getAllPages("/repos/$org/$repo/issues?state=open$labels").mapNotNull { issueOf(it) }
        }

    /**
     * Issue [number] of [org]/[repo]; null when GitHub has none there to give — never was, deleted (410), out of
     * reach (404) — or the number is a pull request's.
     */
    fun getIssue(
        org: String,
        repo: String,
        number: Int,
    ): GitHubIssue? =
        retry("getIssue") {
            try {
                issueOf(get("/repos/$org/$repo/issues/$number"))
            } catch (e: RestClientResponseException) {
                if (e.statusCode.value() in GONE_STATUSES) null else throw e
            }
        }

    /** The comments under issue [number], every page, oldest first. */
    fun issueComments(
        org: String,
        repo: String,
        number: Int,
    ): List<GitHubReviewComment> =
        retry("issueComments") {
            getAllPages("/repos/$org/$repo/issues/$number/comments").map { conversationCommentOf(it) }
        }

    /** Comments on issue [number]. Not retried — a POST repeated after a lost answer would post twice. */
    fun commentOnIssue(
        org: String,
        repo: String,
        number: Int,
        body: String,
    ) {
        post("/repos/$org/$repo/issues/$number/comments", mapOf("body" to body))
    }

    /** Closes issue [number] as completed. Closing a closed issue changes nothing, so it may be retried. */
    fun closeIssue(
        org: String,
        repo: String,
        number: Int,
    ) {
        retry("closeIssue") {
            patch("/repos/$org/$repo/issues/$number", mapOf("state" to "closed", "state_reason" to "completed"))
        }
    }

    /**
     * Approves pull request [number] as the account [token] belongs to: a review with the event APPROVE and no body. No
     * body, so there is nothing in it to answer — [getPrReviewComments] takes only the reviews that have one — while the
     * approval counts like any other ([approvalLogins]).
     *
     * Under [token] alone, never the token in force on the thread: an approval is a person's word, and neither the portal's
     * account nor a task owner's may give it for them. Answers the login GitHub recorded the approval under, or null when
     * its answer names none. A refusal is a [GitHubApiException] carrying GitHub's status and answer. Not retried — a POST
     * repeated after a lost answer would approve twice.
     */
    fun approvePullRequest(
        token: String,
        org: String,
        repo: String,
        number: Int,
    ): String? =
        breakers.call(OrganizationCircuitBreakers.GITHUB) {
            val body =
                try {
                    restClient
                        .post()
                        .uri("/repos/$org/$repo/pulls/$number/reviews")
                        .headers {
                            it.setBearerAuth(token)
                            it.accept = listOf(MediaType.parseMediaType("application/vnd.github+json"))
                        }.contentType(MediaType.APPLICATION_JSON)
                        .body(mapOf("event" to "APPROVE"))
                        .retrieve()
                        .body(String::class.java)
                } catch (e: RestClientResponseException) {
                    throw GitHubApiException("approvePullRequest failed (${e.statusCode}): ${e.responseBodyAsString}", e)
                }
            objectMapper
                .readTree(body ?: "{}")
                .path("user")
                .path("login")
                .asText()
                .takeIf { it.isNotBlank() }
        }

    /**
     * GitHub rejects the WHOLE request — nobody is asked — when the list contains the pull request's own
     * author: 422 "Review cannot be requested from pull request author". Callers build their lists from
     * configuration and cannot know who opened this particular pull request, since the author is the task
     * owner when they hold a personal token and the portal account otherwise. So the author is dropped
     * here, checked against the pull request itself rather than against a setting somebody has to keep in
     * sync with reality.
     *
     * @return the logins actually asked — empty when the author was the only candidate, in which case no
     *   request is sent at all.
     */
    fun requestReviewers(
        org: String,
        repo: String,
        number: Int,
        reviewers: List<String>,
    ): List<String> {
        val asked = reviewersMinusAuthor(reviewers, getPr(org, repo, number).user)
        if (asked.isEmpty()) return emptyList()
        retry("requestReviewers") {
            post("/repos/$org/$repo/pulls/$number/requested_reviewers", mapOf("reviewers" to asked))
        }
        return asked
    }

    /**
     * The paths this pull request changes, so reviewers can be chosen by what was actually touched. Paged:
     * a truncated list would read as "fewer areas changed than really were", and the caller narrows the
     * review request on exactly that answer.
     */
    fun listPrFiles(
        org: String,
        repo: String,
        number: Int,
    ): List<String> =
        guarded("listPrFiles") {
            getAllPages("/repos/$org/$repo/pulls/$number/files")
                .mapNotNull { it["filename"]?.asText() }
                .filter { it.isNotBlank() }
        }

    // --- Branches ---

    fun getBranchSha(
        org: String,
        repo: String,
        branch: String,
    ): String =
        retry("getBranchSha") {
            val node = get("/repos/$org/$repo/git/ref/heads/$branch")
            node["object"]["sha"].asText()
        }

    /** True when [branch] exists on GitHub. Only a 404 means no; any other failure is thrown. */
    fun branchExists(
        org: String,
        repo: String,
        branch: String,
    ): Boolean =
        retry("branchExists") {
            try {
                get("/repos/$org/$repo/git/ref/heads/$branch")
                true
            } catch (e: RestClientResponseException) {
                if (e.statusCode.value() == 404) false else throw e
            }
        }

    /**
     * Creates [branch] from the tip of [fromRef] with [files] (path → content) in ONE new commit on top of it — an empty
     * commit when [files] is empty — and returns that commit's SHA. The ref is created last, pointing at the finished
     * commit, so whatever reacts to the branch appearing (CI) sees that commit on its head.
     *
     * Author and committer are whoever the token in force belongs to, as for every other portal commit.
     */
    fun createBranchWithFiles(
        org: String,
        repo: String,
        branch: String,
        fromRef: String,
        files: Map<String, String>,
        message: String,
    ): String =
        guarded("createBranchWithFiles") {
            val baseSha = get("/repos/$org/$repo/git/ref/heads/$fromRef")["object"]["sha"].asText()
            val baseTree = get("/repos/$org/$repo/git/commits/$baseSha")["tree"]["sha"].asText()
            val tree = if (files.isEmpty()) baseTree else post("/repos/$org/$repo/git/trees", treePayload(baseTree, files))["sha"].asText()
            val commit =
                post(
                    "/repos/$org/$repo/git/commits",
                    mapOf("message" to message, "tree" to tree, "parents" to listOf(baseSha)),
                )["sha"].asText()
            post("/repos/$org/$repo/git/refs", mapOf("ref" to "refs/heads/$branch", "sha" to commit))
            commit
        }

    // --- File Content ---

    /**
     * File names directly under [dirPath] on [ref] — empty when the directory is not there.
     *
     * Probing files one at a time costs a round-trip per miss, and a task mid-pipeline is missing most of
     * its phase documents. One listing answers for the whole directory.
     */
    fun listDirectoryFileNames(
        org: String,
        repo: String,
        dirPath: String,
        ref: String,
    ): List<String> =
        guarded("listDirectoryFileNames") {
            try {
                getList("/repos/$org/$repo/contents/$dirPath?ref=$ref")
                    .filter { it["type"]?.asText() == "file" }
                    .mapNotNull { it["name"]?.asText() }
            } catch (e: RestClientResponseException) {
                // No such directory on that branch is a normal state (nothing written yet), not a failure.
                if (e.statusCode.value() == 404) emptyList() else throw e
            }
        }

    fun getFileContent(
        org: String,
        repo: String,
        path: String,
        ref: String,
    ): String =
        guarded("getFileContent") {
            val node = get("/repos/$org/$repo/contents/$path?ref=$ref")
            val content = node["content"].asText().replace("\n", "")
            String(
                Base64
                    .getDecoder()
                    .decode(content),
            )
        }

    /** [getFileContent], or null when [ref] has no such file — the answer a reader looking for a document expects. */
    fun findFileContent(
        org: String,
        repo: String,
        path: String,
        ref: String,
    ): String? =
        retry("findFileContent") {
            val node =
                try {
                    get("/repos/$org/$repo/contents/$path?ref=$ref")
                } catch (e: RestClientResponseException) {
                    if (e.statusCode.value() == 404) return@retry null else throw e
                }
            String(Base64.getDecoder().decode(node["content"].asText().replace("\n", "")), Charsets.UTF_8)
        }

    /**
     * Writes [content] to [path] on [branch] as one commit — creating the file, or replacing it when the branch
     * already has one — and returns the new commit's SHA, or null when GitHub did not say.
     *
     * Author and committer are both whoever the token in force belongs to: GitHub fills the two from the
     * authenticated user when neither is given, which is the one-identity rule every portal commit follows.
     */
    fun putFileContent(
        org: String,
        repo: String,
        path: String,
        branch: String,
        content: String,
        message: String,
    ): String? =
        guarded("putFileContent") {
            val existingSha =
                try {
                    get("/repos/$org/$repo/contents/$path?ref=$branch")["sha"]?.asText()
                } catch (e: RestClientResponseException) {
                    // Not there yet is the normal case for a phase's first document, not a failure.
                    if (e.statusCode.value() == 404) null else throw e
                }
            put("/repos/$org/$repo/contents/$path", contentsPayload(message, content, branch, existingSha))["commit"]
                ?.get("sha")
                ?.asText()
        }

    /** Deletes [path] from [branch] as one commit; false when the branch has no such file. */
    fun deleteFileContent(
        org: String,
        repo: String,
        path: String,
        branch: String,
        message: String,
    ): Boolean =
        guarded("deleteFileContent") {
            val sha =
                try {
                    get("/repos/$org/$repo/contents/$path?ref=$branch")["sha"]?.asText()
                } catch (e: RestClientResponseException) {
                    if (e.statusCode.value() == 404) null else throw e
                } ?: return@guarded false
            deleteWithBody("/repos/$org/$repo/contents/$path", mapOf("message" to message, "sha" to sha, "branch" to branch))
            true
        }

    // --- Health ---

    /**
     * GitHub's connection check, as the open project uses it: a call that costs nothing of the rate limit, with the
     * portal's own token. Returns when GitHub accepts the token; throws [ConnectionCheckFailed] with why not — no token
     * set, a token GitHub refuses, a GitHub that does not answer — in a sentence that says what to do
     * ([GitHubAuthTrouble.atConnectionCheck]). An address Cruise does not reach is said as it is ([OutboundAddressRefused]).
     */
    fun check() {
        try {
            token()
        } catch (e: OutboundAddressRefused) {
            throw e
        } catch (e: IntegrationException) {
            throw ConnectionCheckFailed(GitHubAuthTrouble.NO_PORTAL_TOKEN, e)
        }
        try {
            get("/rate_limit")
        } catch (e: OutboundAddressRefused) {
            throw e
        } catch (e: Exception) {
            throw ConnectionCheckFailed(GitHubAuthTrouble.atConnectionCheck(e), e)
        }
    }

    /** Whether GitHub answers ([check]), for a caller that needs no reason. */
    fun checkHealth(): Boolean =
        try {
            check()
            true
        } catch (e: OutboundAddressRefused) {
            throw e
        } catch (_: Exception) {
            false
        }

    /**
     * The account a token belongs to. Used to author commits as the person, not as the bot: GitHub links a
     * commit to an account by the author email, so it has to be an address that account owns.
     */
    fun userForToken(token: String): GitHubAccount? {
        val body =
            restClient
                .get()
                .uri("/user")
                .headers { it.setBearerAuth(token) }
                .retrieve()
                .body(String::class.java) ?: return null
        val node = objectMapper.readTree(body)
        val login = node["login"]?.asText()?.takeIf { it.isNotBlank() } ?: return null
        return GitHubAccount(
            login = login,
            id = node["id"]?.asLong(),
            name = node["name"]?.let { if (it.isNull) null else it.asText() }?.takeIf { it.isNotBlank() },
            email = node["email"]?.let { if (it.isNull) null else it.asText() }?.takeIf { it.isNotBlank() },
        )
    }

    fun checkHealthWithToken(token: String): Boolean {
        val body =
            restClient
                .get()
                .uri("/user")
                .headers { it.setBearerAuth(token) }
                .retrieve()
                .body(String::class.java)
        return body != null
    }

    /**
     * The status GitHub answers for `GET /repos/{org}/{repo}` with [token]: 200 when the token can see the
     * repository, 404 when it cannot (GitHub hides a private repository rather than admitting it exists),
     * 401 when the token itself is dead.
     *
     * Deliberately not [retry]-wrapped and it never throws on a status — here the status IS the answer.
     * Only a failure to reach GitHub at all propagates.
     */
    fun repoAccessStatus(
        token: String,
        org: String,
        repo: String,
    ): Int =
        try {
            restClient
                .get()
                .uri("/repos/$org/$repo")
                .headers { it.setBearerAuth(token) }
                .retrieve()
                .toBodilessEntity()
                .statusCode
                .value()
        } catch (e: RestClientResponseException) {
            e.statusCode.value()
        }

    // --- Organization ---

    /**
     * Everyone in the organization, for the reviewer pickers in the settings screen. Paged on purpose: an
     * org outgrows GitHub's one page, and a truncated list would quietly hide people the operator is looking
     * for. Empty logins are dropped — a row GitHub sends without one cannot be asked for a review anyway.
     */
    fun listOrgMembers(org: String): List<GitHubMember> =
        guarded("listOrgMembers") {
            getAllPages("/orgs/$org/members")
                .map { toMember(it) }
                .filter { it.login.isNotBlank() }
        }

    /**
     * Everyone who can be asked to review in [repo] — which is not the same question as who is in the
     * organization. GitHub only accepts a review request from an account with access to the repository, so
     * this list is both narrower and more useful: it includes outside collaborators and reviewer bots that
     * are in no organization, and excludes members who could not be asked anyway.
     *
     * `affiliation=all` on purpose — the default, spelled out because the narrower values would drop exactly
     * the people this is for.
     */
    fun listRepoCollaborators(
        org: String,
        repo: String,
    ): List<GitHubMember> =
        guarded("listRepoCollaborators") {
            getAllPages("/repos/$org/$repo/collaborators?affiliation=all")
                .map { toMember(it) }
                .filter { it.login.isNotBlank() }
        }

    // --- HTTP helpers ---

    private fun get(path: String): JsonNode {
        val body =
            restClient
                .get()
                .uri(path)
                .headers(authHeaders())
                .retrieve()
                .body(String::class.java)
        return objectMapper.readTree(body)
    }

    private fun getList(path: String): List<JsonNode> {
        val body =
            restClient
                .get()
                .uri(path)
                .headers(authHeaders())
                .retrieve()
                .body(String::class.java)
        val tree = objectMapper.readTree(body)
        return if (tree.isArray) tree.toList() else listOf(tree)
    }

    /**
     * Every row of [path], following GitHub's `Link: rel="next"` header instead of stopping at the first
     * page of 30.
     *
     * Pagination is opt-in rather than the default for [getList]: some listings only ever want their first
     * page (the merged-PR lookup sorts by `updated` descending and would otherwise walk the whole history
     * of the repository). It is the listings whose answer is a COUNT that are wrong when truncated —
     * reviews come back oldest-first and approvals are the newest rows, so a first-page-only read of a busy
     * pull request reports too few approvals, and misses a standing CHANGES_REQUESTED entirely.
     *
     * A next page is followed on the GitHub API's own server only ([SameServer]): the token goes with it, and a `Link` naming
     * any other server is refused ([OutboundAddressRefused]) rather than sent there or cut short into a wrong count.
     */
    private fun getAllPages(path: String): List<JsonNode> {
        val nodes = mutableListOf<JsonNode>()
        val api = URI.create(sources.git().apiUrl)
        var next: URI? = URI.create(sources.git().apiUrl + withPerPage(path))
        var pages = 0
        while (next != null) {
            val response =
                restClient
                    .get()
                    .uri(next)
                    .headers(authHeaders())
                    .retrieve()
                    .toEntity(String::class.java)
            val tree = objectMapper.readTree(response.body ?: "[]")
            if (tree.isArray) nodes.addAll(tree.toList()) else nodes.add(tree)
            pages++
            next = nextPageLink(response.headers.getFirst(HttpHeaders.LINK))?.let { URI.create(it) }
            if (next != null && !SameServer.of(api, next)) {
                throw OutboundAddressRefused(
                    "GitHub's next page of $path is on ${next.host}, not on ${api.host}, the GitHub API Cruise calls: its token " +
                        "is not sent there",
                )
            }
            if (next != null && pages >= MAX_PAGES) {
                // Never a silent cap: a truncated count is exactly the failure this method exists to fix.
                logger.warn { "GitHub listing $path stopped after $MAX_PAGES pages (${nodes.size} rows) — later rows unread" }
                next = null
            }
        }
        return nodes
    }

    private fun post(
        path: String,
        payload: Any,
    ): JsonNode {
        val body =
            restClient
                .post()
                .uri(path)
                .headers(authHeaders())
                .contentType(MediaType.APPLICATION_JSON)
                .body(payload)
                .retrieve()
                .body(String::class.java)
        return objectMapper.readTree(body ?: "{}")
    }

    private fun patch(
        path: String,
        payload: Any,
    ): JsonNode {
        val body =
            restClient
                .patch()
                .uri(path)
                .headers(authHeaders())
                .contentType(MediaType.APPLICATION_JSON)
                .body(payload)
                .retrieve()
                .body(String::class.java)
        return objectMapper.readTree(body ?: "{}")
    }

    private fun put(
        path: String,
        payload: Any,
    ): JsonNode {
        val body =
            restClient
                .put()
                .uri(path)
                .headers(authHeaders())
                .contentType(MediaType.APPLICATION_JSON)
                .body(payload)
                .retrieve()
                .body(String::class.java)
        return objectMapper.readTree(body ?: "{}")
    }

    private fun delete(path: String) {
        restClient
            .delete()
            .uri(path)
            .headers(authHeaders())
            .retrieve()
            .toBodilessEntity()
    }

    private fun deleteWithBody(
        path: String,
        payload: Any,
    ) {
        restClient
            .method(HttpMethod.DELETE)
            .uri(path)
            .headers(authHeaders())
            .contentType(MediaType.APPLICATION_JSON)
            .body(payload)
            .retrieve()
            .toBodilessEntity()
    }

    /**
     * [retry] inside the GitHub circuit breaker of the organization the call is made for ([OrganizationCircuitBreakers]): the
     * breaker sees one call, whatever its retries, and while it is open the call is refused before anything is sent.
     */
    private fun <T> guarded(
        operation: String,
        block: () -> T,
    ): T = breakers.call(OrganizationCircuitBreakers.GITHUB) { retry(operation, block) }

    /** How often a call is repeated is `sources.git`'s retry policy. */
    private fun <T> retry(
        operation: String,
        block: () -> T,
    ): T {
        val policy = sources.git().retry
        return RetryHelper.withRetry(service = "GitHub", maxAttempts = policy.attempts, delayMs = policy.delayMs) {
            try {
                block()
            } catch (e: RestClientResponseException) {
                throw GitHubApiException("$operation failed (${e.statusCode}): ${e.responseBodyAsString}", e)
            }
        }
    }

    private fun JsonNode.toPr() =
        GitHubPr(
            number = this["number"].asInt(),
            title = this["title"].asText(),
            state = this["state"].asText(),
            headRef = this["head"]["ref"].asText(),
            baseRef = this["base"]["ref"].asText(),
            user = this["user"]["login"].asText(),
            assignees = (this["assignees"] ?: emptyList<JsonNode>()).map { it["login"].asText() },
            mergeable = this["mergeable"]?.let { if (it.isNull) null else it.asBoolean() },
            mergeableState = this["mergeable_state"]?.asText(),
            merged = this["merged"]?.asBoolean() ?: (this["merged_at"]?.let { !it.isNull } ?: false),
            mergedAt = this["merged_at"]?.let { if (it.isNull) null else it.asText() },
            changedFiles = this["changed_files"]?.takeIf { it.isInt }?.asInt(),
        )

    companion object {
        /** `/repos/{owner}/{name}` — the repository part of a REST path. */
        private val REPOSITORY_PATH = Regex("""^/repos/[^/]+/[^/]+""")

        /** One inline review comment, with the thread it replies in (`in_reply_to_id`) when it is a reply. */
        internal fun inlineCommentOf(node: JsonNode): GitHubReviewComment =
            GitHubReviewComment(
                id = node["id"].asLong(),
                user = node["user"]["login"].asText(),
                body = node["body"].asText(),
                path = node["path"]?.asText(),
                createdAt = node["created_at"].asText(),
                inReplyToId = node["in_reply_to_id"]?.takeUnless { it.isNull }?.asLong(),
            )

        /** What GitHub answers for an issue it has no more: not there or out of reach (404), deleted (410). */
        private val GONE_STATUSES = setOf(404, 410)

        /**
         * One issue of a listing or a read; null for a pull request — the issues API returns those as well, marked by a
         * `pull_request` field.
         */
        internal fun issueOf(node: JsonNode): GitHubIssue? {
            if (node.hasNonNull("pull_request")) return null
            return GitHubIssue(
                number = node["number"].asInt(),
                title = node["title"]?.asText() ?: "",
                body = node["body"]?.takeUnless { it.isNull }?.asText(),
                state = node["state"]?.asText() ?: "open",
                htmlUrl = node["html_url"]?.takeUnless { it.isNull }?.asText(),
                labels = (node["labels"] ?: emptyList<JsonNode>()).mapNotNull { label -> label["name"]?.asText()?.takeIf { it.isNotBlank() } },
                user = node["user"]?.get("login")?.asText(),
            )
        }

        /** One comment in a pull request's conversation: no file, no thread. */
        internal fun conversationCommentOf(node: JsonNode): GitHubReviewComment =
            GitHubReviewComment(
                id = node["id"].asLong(),
                user = node["user"]["login"].asText(),
                body = node["body"]?.asText() ?: "",
                path = null,
                createdAt = node["created_at"]?.asText() ?: "",
                authorAssociation = node["author_association"]?.takeUnless { it.isNull }?.asText(),
                htmlUrl = node["html_url"]?.takeUnless { it.isNull }?.asText(),
            )

        /** GitHub's maximum page size — one round trip where the default 30 would take four. */
        private const val PER_PAGE = 100

        /** How many pages [getAllPages] follows before it stops and warns; 1000 rows is far past any real PR. */
        private const val MAX_PAGES = 10

        /** Resolution of a pull request's review threads, a page of 100 at a time. */
        private const val REVIEW_THREADS_QUERY =
            "query(\$owner: String!, \$repo: String!, \$number: Int!, \$cursor: String) {" +
                " repository(owner: \$owner, name: \$repo) { pullRequest(number: \$number) {" +
                " reviewThreads(first: 100, after: \$cursor) { pageInfo { hasNextPage endCursor } nodes { isResolved } } } } }"

        /**
         * The `rel="next"` URL from a GitHub `Link` header, or null on the last page (where GitHub sends
         * only `prev`/`first`). The rel is matched exactly, so a `rel="nextish"` is not a next page.
         */
        internal fun nextPageLink(header: String?): String? {
            if (header.isNullOrBlank()) return null
            return header.split(',').firstNotNullOfOrNull { link ->
                val parts = link.split(';')
                val url = parts.firstOrNull()?.trim()?.removeSurrounding("<", ">")
                if (url.isNullOrBlank()) return@firstNotNullOfOrNull null
                if (parts.drop(1).any { it.trim().removeSuffix(";") == "rel=\"next\"" }) url else null
            }
        }

        /** [path] with GitHub's largest page size, unless the caller already asked for a size of its own. */
        internal fun withPerPage(path: String): String =
            when {
                path.contains("per_page=") -> path
                path.contains('?') -> "$path&per_page=$PER_PAGE"
                else -> "$path?per_page=$PER_PAGE"
            }

        /** The Git Data API tree for [files] on top of [baseTree]: regular files, content inline. */
        internal fun treePayload(
            baseTree: String,
            files: Map<String, String>,
        ): Map<String, Any> =
            mapOf(
                "base_tree" to baseTree,
                "tree" to files.map { (path, content) -> mapOf("path" to path, "mode" to "100644", "type" to "blob", "content" to content) },
            )

        /**
         * The body of a Contents API write. [sha] is the blob being replaced: required to replace a file, and
         * absent when creating one.
         */
        internal fun contentsPayload(
            message: String,
            content: String,
            branch: String,
            sha: String?,
        ): Map<String, String> =
            buildMap {
                put("message", message)
                put(
                    "content",
                    Base64
                        .getEncoder()
                        .encodeToString(content.toByteArray(Charsets.UTF_8)),
                )
                put("branch", branch)
                if (sha != null) put("sha", sha)
            }

        /**
         * The reviewers of [reviewers] who may actually be asked, given that [author] opened the pull
         * request. GitHub compares logins case-insensitively and rejects the entire request if the author
         * is among them, so this is subtraction, not validation: what is left is what gets asked.
         */
        internal fun reviewersMinusAuthor(
            reviewers: List<String>,
            author: String,
        ): List<String> = reviewers.filterNot { it.trim().equals(author.trim(), ignoreCase = true) }

        /**
         * The current verdict of each reviewer. GitHub returns the whole review history oldest-first, and
         * only these three states replace a standing one — a plain COMMENTED review leaves the previous
         * verdict alone, which is why it is not among them.
         */
        internal fun latestStateByUser(reviews: List<GitHubReview>): Map<String, String> {
            val latest = mutableMapOf<String, String>()
            for (review in reviews) {
                if (review.state in VERDICT_STATES) latest[review.user] = review.state
            }
            return latest
        }

        /** Who currently approves. */
        internal fun approvedLogins(reviews: List<GitHubReview>): List<String> =
            latestStateByUser(reviews).filterValues { it == "APPROVED" }.keys.toList()

        /** Whose latest review is CHANGES_REQUESTED (a later APPROVED/DISMISSED clears it). */
        internal fun changeRequestedLogins(reviews: List<GitHubReview>): List<String> =
            latestStateByUser(reviews).filterValues { it == "CHANGES_REQUESTED" }.keys.toList()

        private val VERDICT_STATES = setOf("APPROVED", "CHANGES_REQUESTED", "DISMISSED")

        /**
         * One row of `/orgs/{org}/members`. An absent avatar stays null so the UI falls back to initials
         * rather than requesting an empty URL.
         */
        internal fun toMember(node: JsonNode): GitHubMember =
            GitHubMember(
                login = node["login"]?.asText() ?: "",
                id = node["id"]?.takeIf { it.isNumber }?.asLong(),
                avatarUrl = node["avatar_url"]?.asText()?.takeIf { it.isNotBlank() },
            )

        private val CHECK_FAILURE_CONCLUSIONS =
            setOf("failure", "timed_out", "cancelled", "action_required", "startup_failure", "stale")

        /**
         * Pure CI-state derivation (testable). [combinedState] is the combined commit-status state
         * ("success"/"failure"/"pending"/""); [statusCount] is how many statuses exist (a "pending"
         * combined state with zero statuses is GitHub's default, not a real running build);
         * [checkConclusions] are per-check-run conclusions, with "pending" for not-yet-completed runs.
         * Precedence: FAILURE > PENDING > SUCCESS > NONE.
         */
        internal fun deriveCiState(
            combinedState: String,
            statusCount: Int,
            checkConclusions: List<String>,
        ): CiState =
            when {
                combinedState == "failure" || checkConclusions.any { it in CHECK_FAILURE_CONCLUSIONS } -> CiState.FAILURE
                (combinedState == "pending" && statusCount > 0) || checkConclusions.any { it == "pending" } -> CiState.PENDING
                combinedState == "success" || checkConclusions.any { it == "success" } -> CiState.SUCCESS
                else -> CiState.NONE
            }

        /**
         * One GraphQL page of a pull request's review threads. GraphQL answers 200 even when it failed, with the reason
         * in `errors` — so an `errors` entry, or an answer with no pull request in it, is a failure here and never a
         * zero: a zero would tell a person there is nothing left to resolve.
         *
         * An error GitHub gave a type to (NOT_FOUND, FORBIDDEN…) says what is wrong with the question, and asking again
         * gets the same answer. One without a type is GitHub failing to answer — "Something went wrong while executing
         * your query", a timeout on its side — and carries [GraphQlFailure] as its cause, which is what makes
         * [com.synder.cruise.integration.RetryHelper] try again, as it does for a 5xx.
         */
        internal fun unresolvedThreadsPage(response: JsonNode): ReviewThreadsPage {
            val errors = response["errors"]
            if (errors != null && errors.isArray && errors.size() > 0) {
                val reasons = errors.joinToString("; ") { it["message"]?.asText() ?: it.toString() }
                val untyped = errors.all { it["type"] == null || it["type"].isNull }
                throw GitHubApiException("GraphQL reviewThreads failed: $reasons", GraphQlFailure(reasons).takeIf { untyped })
            }
            val threads =
                response
                    .path("data")
                    .path("repository")
                    .path("pullRequest")
                    .path("reviewThreads")
            if (!threads.isObject) throw GitHubApiException("GraphQL reviewThreads: the answer has no pull request")
            val nodes = threads.path("nodes")
            if (!nodes.isArray || nodes.any { !it.path("isResolved").isBoolean }) {
                throw GitHubApiException("GraphQL reviewThreads: a thread came back without isResolved")
            }
            val unresolved = nodes.count { !it.path("isResolved").booleanValue() }
            val pageInfo = threads.path("pageInfo")
            val next = pageInfo.path("endCursor").takeIf { pageInfo.path("hasNextPage").asBoolean(false) && it.isTextual }?.asText()
            return ReviewThreadsPage(unresolved, next)
        }
    }
}

/** GitHub's GraphQL API failing to answer, rather than refusing the question: worth another attempt. */
private class GraphQlFailure(
    message: String,
) : RuntimeException(message)
