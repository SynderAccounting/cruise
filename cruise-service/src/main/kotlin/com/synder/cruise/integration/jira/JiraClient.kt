package com.synder.cruise.integration.jira

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.integration.ConnectionCheckFailed
import com.synder.cruise.integration.ConnectionTrouble
import com.synder.cruise.integration.CredentialResolver
import com.synder.cruise.integration.IntegrationHttp
import com.synder.cruise.integration.IntegrationKeys
import com.synder.cruise.integration.JiraApiException
import com.synder.cruise.integration.JiraTransitionException
import com.synder.cruise.integration.OrganizationCircuitBreakers
import com.synder.cruise.integration.OutboundAddressRefused
import com.synder.cruise.integration.RetryHelper
import com.synder.cruise.integration.SameServer
import com.synder.cruise.integration.jira.atlassian.JiraAtlassianAccess
import com.synder.cruise.sources.SourceSettings
import java.io.InputStream
import java.net.URI
import java.net.URLEncoder
import java.time.Instant
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import mu.KotlinLogging
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClient
import org.springframework.web.client.RestClientResponseException

private val logger = KotlinLogging.logger {}

@Component
class JiraClient(
    private val credentialResolver: CredentialResolver,
    private val objectMapper: ObjectMapper,
    http: IntegrationHttp,
    private val sources: SourceSettings,
    /** Jira through Atlassian, when the organization connected it so; else the site with the token. */
    private val atlassian: JiraAtlassianAccess,
    /** The circuit breakers of the organizations' Jira; a client a test builds by hand has its own. */
    private val breakers: OrganizationCircuitBreakers = OrganizationCircuitBreakers.ofDefaults(),
) {
    /** Time-limited ([IntegrationHttp]): a Jira that takes the connection and never answers fails the call, not the thread. */
    private val restClient: RestClient = http.restClient().build()

    /**
     * The Jira site: the one connected through Atlassian, else the JIRA_URL setting — resolved per call so a manager can
     * repoint the instance without a restart. Trailing slashes trimmed so a path never makes a double slash.
     */
    fun baseUrl(): String = (atlassian.site() ?: credentialResolver.resolve(IntegrationKeys.JIRA_URL)).trimEnd('/')

    /** Where a human reads an issue — the base of every issue link the portal renders. */
    fun browseBaseUrl(): String = "${baseUrl()}/browse"

    /**
     * Where one call goes and how it is signed: to the site with the account's API token, or — the organization connected
     * Jira through Atlassian — to Atlassian's API for the site with the connection's access token.
     */
    private class Target(
        val base: String,
        val site: String,
        val authorize: (HttpHeaders) -> Unit,
    ) {
        fun url(path: String): String = base + path

        /** An address Jira answered with — an attachment's content — sent where the calls go when it names the site. */
        fun absolute(address: String): String = if (base != site && address.startsWith("$site/")) base + address.removePrefix(site) else address

        /**
         * [address], an address Jira answered with, as it is sent with this target's credentials: only on the server the calls
         * go to ([SameServer]). One that names any other server is refused ([OutboundAddressRefused]): it is never connected to.
         */
        fun own(address: String): URI {
            val uri = URI.create(address)
            val api = URI.create(base)
            if (!SameServer.of(api, uri)) {
                throw OutboundAddressRefused(
                    "Jira's attachment link is on ${uri.host}, not on ${api.host}, the Jira Cruise calls: its credentials are not " +
                        "sent there",
                )
            }
            return uri
        }

        /** The call's headers: signed, and JSON. */
        val json: (HttpHeaders) -> Unit = { headers ->
            authorize(headers)
            headers.contentType = MediaType.APPLICATION_JSON
        }
    }

    private fun target(): Target {
        atlassian.route()?.let { route ->
            return Target(route.apiBase, route.siteUrl.trimEnd('/')) { it.setBearerAuth(route.accessToken) }
        }
        val site = credentialResolver.resolve(IntegrationKeys.JIRA_URL).trimEnd('/')
        return Target(site, site) { headers ->
            headers.setBasicAuth(credentialResolver.resolve(IntegrationKeys.JIRA_EMAIL), credentialResolver.resolve(IntegrationKeys.JIRA_TOKEN))
        }
    }

    /**
     * The fields an issue is read with: Jira's own, which are the same on every Jira, and the custom fields behind each
     * role, which every Jira numbers its own — `sources.jira` names them. A role whose id is empty — a field this Jira does not
     * have, as a new organization starts — is not asked for: Jira would refuse an empty name.
     */
    internal fun issueFields(): String {
        val ids = sources.jira().fields
        return listOf(
            "summary",
            "status",
            "issuetype",
            "assignee",
            ids.qa,
            ids.po,
            ids.score,
            ids.flagged,
            ids.affectedProducts,
            ids.affectedProjects,
            "fixVersions",
            "subtasks",
            ids.migrationConfig,
            "parent",
            "timespent",
            "aggregatetimespent",
            ids.testServer,
            "description",
            "labels",
            "reporter",
        ).filter { it.isNotBlank() }
            .joinToString(",")
    }

    /**
     * The custom fields this portal reads, by what it uses them for — `sources.jira`'s, so on another Jira they are that
     * Jira's. The settings inspector resolves each against a project to show which ones actually land. The QA hand-over's
     * fields are not here: Settings names them, and the inspector adds them from there.
     */
    fun portalFields(): Map<String, String> {
        val ids = sources.jira().fields
        return linkedMapOf(
            "Affected Projects → task repositories" to ids.affectedProjects,
            "Test server → QA environment" to ids.testServer,
            "QA instructions" to ids.qa,
            "Score" to ids.score,
            "Team Effort" to ids.teamEffort,
            "Affected Products" to ids.affectedProducts,
            "Flagged" to ids.flagged,
        )
    }

    // --- Search ---

    fun searchIssues(
        jql: String,
        maxResults: Int = 100,
    ): JiraSearchResult =
        guarded("searchIssues") {
            val fields = issueFields()
            val node =
                post(
                    "/rest/api/3/search/jql",
                    mapOf(
                        "jql" to jql,
                        "maxResults" to maxResults,
                        "fields" to fields.split(","),
                    ),
                )
            val issues = (node["issues"] ?: emptyList<JsonNode>()).map { it.toJiraIssue() }
            JiraSearchResult(issues = issues, total = node["total"]?.asInt() ?: issues.size)
        }

    fun getIssue(issueKey: String): JiraIssue =
        guarded("getIssue") {
            val fields = issueFields()
            val node = get("/rest/api/3/issue/$issueKey?fields=$fields")
            node.toJiraIssue()
        }

    /**
     * The manager-mapped extra context fields of [issueKey], flattened to text — id → text, blank and
     * absent dropped. The issue view's "tabs" are only a UI grouping: any field, whatever tab it sits
     * on, is fetchable by id, which is how a Technical-details tab reaches the agent at all.
     */
    fun getContextFields(
        issueKey: String,
        fieldIds: List<String>,
    ): Map<String, String> =
        guarded("getContextFields") {
            val fields = fieldIds.joinToString(",") { it.trim() }
            parseContextFields(get("/rest/api/3/issue/$issueKey?fields=${fields.encodeUrl()}"), fieldIds)
        }

    // --- Transitions ---

    fun getTransitions(issueKey: String): List<JiraTransition> =
        retry("getTransitions") {
            val node = get("/rest/api/3/issue/$issueKey/transitions")
            (node["transitions"] ?: emptyList<JsonNode>()).map {
                val toNode = it["to"]
                val toStatus = toNode?.takeUnless { n -> n.isNull }?.get("name")?.asText()
                JiraTransition(id = it["id"].asText(), name = it["name"].asText(), toStatus = toStatus)
            }
        }

    fun transitionIssue(
        issueKey: String,
        transitionId: String,
    ) = retry("transitionIssue") {
        post(
            "/rest/api/3/issue/$issueKey/transitions",
            mapOf(
                "transition" to mapOf("id" to transitionId),
            ),
        )
    }

    /**
     * Transitions [issueKey] to the status named [targetStatus] by matching the transition's DESTINATION
     * status (`to.name`), falling back to the transition's own name. Matching the destination is what makes
     * this work when a workflow's transition names differ from its status names — common for Bug /
     * Acceptance Bug sub-tasks, whose workflow differs from the parent task.
     */
    fun transitionToStatus(
        issueKey: String,
        targetStatus: String,
    ) {
        val issue = getIssue(issueKey)
        if (issue.status.equals(targetStatus, ignoreCase = true)) {
            logger.info { "$issueKey is already in '$targetStatus' — skipping transition" }
            return
        }
        val transitions = getTransitions(issueKey)
        val transition =
            transitions.find { it.toStatus?.equals(targetStatus, ignoreCase = true) == true }
                ?: transitions.find { it.name.equals(targetStatus, ignoreCase = true) }
                ?: throw JiraTransitionException(issueKey, targetStatus)
        transitionIssue(issueKey, transition.id)
        logger.info { "Transitioned $issueKey to '$targetStatus' (transition='${transition.name}', id=${transition.id})" }
    }

    /** Creates a Jira issue and returns its key (e.g. "PROJ-1234"). */
    fun createIssue(
        projectKey: String,
        summary: String,
        description: String,
        issueType: String = "Task",
        extraFields: Map<String, Any?> = emptyMap(),
    ): String =
        retry("createIssue") {
            val node = post("/rest/api/3/issue", buildCreateIssuePayload(projectKey, summary, description, issueType, extraFields))
            node["key"]?.asText() ?: throw JiraApiException("createIssue returned no key: ${node.toString().take(200)}")
        }

    // --- Field Updates ---

    fun updateFields(
        issueKey: String,
        fields: Map<String, Any?>,
    ) = retry("updateFields") {
        put("/rest/api/3/issue/$issueKey", mapOf("fields" to fields))
    }

    // --- Flag Comment ---

    fun getFlagComment(issueKey: String): String? =
        try {
            val node = get("/rest/api/3/issue/$issueKey/comment?orderBy=-created&maxResults=5")
            val comments = node["comments"] ?: return null
            for (comment in comments) {
                val text = extractCommentText(comment["body"])
                if (text.startsWith("Flag added", ignoreCase = true)) {
                    return text.removePrefix("Flag added").trim()
                }
            }
            null
        } catch (_: Exception) {
            null
        }

    private fun extractCommentText(body: JsonNode?): String {
        if (body == null) return ""
        val sb = StringBuilder()
        for (block in body["content"] ?: emptyList()) {
            for (inline in block["content"] ?: emptyList()) {
                sb.append(inline["text"]?.asText() ?: "")
            }
        }
        return sb.toString().trim()
    }

    // --- Image Attachments ---

    /** Image attachments (QA screenshots) on an issue — metadata only; how many and how large is `sources.jira`'s. */
    fun getImageAttachments(issueKey: String): List<JiraAttachment> =
        retry("getImageAttachments") {
            parseImageAttachments(get("/rest/api/3/issue/$issueKey?fields=attachment"))
        }

    internal fun parseImageAttachments(node: JsonNode): List<JiraAttachment> {
        val limits = sources.jira().images
        return (node["fields"]?.get("attachment") ?: return emptyList())
            .mapNotNull { a ->
                val mime = a["mimeType"]?.asText() ?: return@mapNotNull null
                if (!mime.startsWith("image/")) return@mapNotNull null
                val size = a["size"]?.asLong() ?: 0L
                if (size > limits.maxBytes) return@mapNotNull null
                JiraAttachment(
                    filename = a["filename"]?.asText() ?: return@mapNotNull null,
                    mimeType = mime,
                    sizeBytes = size,
                    contentUrl = a["content"]?.asText() ?: return@mapNotNull null,
                )
            }.take(limits.maxCount)
    }

    /**
     * Appends `redirect=false` to [contentUrl] so that Jira Cloud returns the attachment bytes
     * directly (HTTP 200) instead of issuing a 303 redirect to signed media storage. The JDK
     * HttpClient [IntegrationHttp] sends on never follows redirects, so without this param the 303
     * response would yield an empty body.
     */
    internal fun attachmentDownloadUrl(contentUrl: String): String =
        if (contentUrl.contains('?')) "$contentUrl&redirect=false" else "$contentUrl?redirect=false"

    /**
     * Raw bytes of an attachment via its absolute content URL. Appends `redirect=false` so Jira
     * serves the bytes directly (no redirect needed on a client that never follows them). A URL on
     * any server but the one the calls go to is refused, never sent the credentials ([Target.own]).
     */
    fun downloadAttachment(contentUrl: String): ByteArray =
        retry("downloadAttachment") {
            val target = target()
            restClient
                .get()
                .uri(target.own(attachmentDownloadUrl(target.absolute(contentUrl))))
                .headers(target.json)
                .retrieve()
                .body(ByteArray::class.java) ?: ByteArray(0)
        }

    // --- The source collector's reads ---

    /**
     * The whole issue as Jira has it — every field ([fields] `*all`) and, [withNames], what each one is called — for the
     * source collector's ticket.md, which renders all of them rather than the few a prompt is given.
     */
    fun issueDocument(
        issueKey: String,
        fields: String = "*all",
        withNames: Boolean = true,
    ): JsonNode =
        retry("issueDocument") {
            get("/rest/api/3/issue/${issueKey.encodeUrl()}?fields=$fields" + if (withNames) "&expand=names" else "")
        }

    /** Every comment of the issue, oldest first, as Jira's records with their rich-text bodies — page after page. */
    fun allCommentDocuments(issueKey: String): List<JsonNode> =
        pagedComments { startAt ->
            retry("allCommentDocuments") {
                get("/rest/api/3/issue/${issueKey.encodeUrl()}/comment?startAt=$startAt&maxResults=$COMMENT_PAGE&orderBy=created")
            }
        }

    /** Pages of comments until Jira has no more; [page] reads the page that starts at an index. */
    internal fun pagedComments(page: (Int) -> JsonNode): List<JsonNode> {
        val all = mutableListOf<JsonNode>()
        repeat(MAX_COMMENT_PAGES) {
            val node = page(all.size)
            val comments = node["comments"]?.takeIf { it.isArray }?.toList().orEmpty()
            all += comments
            if (comments.isEmpty() || all.size >= (node["total"]?.asInt() ?: all.size)) return all
        }
        return all
    }

    /** The issue's Web links as Jira's records — the link, its title, the application it came from. */
    fun remoteLinkDocuments(issueKey: String): List<JsonNode> =
        retry("remoteLinkDocuments") {
            get("/rest/api/3/issue/${issueKey.encodeUrl()}/remotelink").let { if (it.isArray) it.toList() else emptyList() }
        }

    /** When the issue last changed: what a phase start compares a snapshot against. */
    fun issueUpdatedAt(issueKey: String): Instant? =
        retry("issueUpdatedAt") { updatedOf(get("/rest/api/3/issue/${issueKey.encodeUrl()}?fields=updated")) }

    internal fun updatedOf(node: JsonNode): Instant? =
        node["fields"]
            ?.get("updated")
            ?.takeIf { it.isTextual }
            ?.let { parseJiraTimestamp(it.asText()) }

    /**
     * An attachment's bytes as a stream, handed to [consume] while the answer is open — so the collector writes a file to
     * disk without ever holding it in memory. Not retried: a file that fails is recorded as not loaded, and the next
     * snapshot tries again. A URL on any server but the one the calls go to is refused, as for [downloadAttachment].
     */
    fun <T> streamAttachment(
        contentUrl: String,
        consume: (InputStream) -> T,
    ): T {
        val target = target()
        return restClient
            .get()
            .uri(target.own(attachmentDownloadUrl(target.absolute(contentUrl))))
            .headers(target.json)
            .exchange { _, response ->
                if (response.statusCode.isError) throw JiraApiException("attachment download failed (${response.statusCode})")
                consume(response.body)
            }
    }

    // --- Comments ---

    /** Last [max] comments on an issue, oldest first. Plain text extracted from ADF; blanks dropped. */
    fun getComments(
        issueKey: String,
        max: Int,
    ): List<JiraComment> =
        retry("getComments") {
            parseComments(get("/rest/api/3/issue/$issueKey/comment?orderBy=-created&maxResults=$max"))
        }

    /**
     * The most recent move of [issueKey] into [status], or null if it was never in it.
     *
     * Reads the issue's changelog, which is the only place the *time* of a transition exists — the issue
     * itself carries only where it is now. The portal polls Jira every quarter of an hour, so "when did
     * this happen" cannot be inferred from when it was noticed: half an hour of comments would fall
     * outside a window measured that way, and the person who moved it would be unknown.
     *
     * Status names are compared case-insensitively and trimmed, like everywhere else the status map is
     * used — Jira's own display strings drift in casing between projects.
     */
    fun lastTransitionTo(
        issueKey: String,
        status: String,
    ): JiraStatusChange? =
        retry("lastTransitionTo") {
            parseStatusChanges(get("/rest/api/3/issue/${issueKey.encodeUrl()}?expand=changelog&fields=status"))
                .lastOrNull { it.to.trim().equals(status.trim(), ignoreCase = true) }
        }

    /** Status transitions from a `?expand=changelog` issue read, oldest first. */
    internal fun parseStatusChanges(node: JsonNode): List<JiraStatusChange> =
        (node["changelog"]?.get("histories") ?: return emptyList())
            .flatMap { history ->
                val at = history["created"]?.asText()?.let { parseJiraTimestamp(it) }
                val author = history["author"]?.get("displayName")?.asText()
                (history["items"] ?: return@flatMap emptyList())
                    .filter { it["field"]?.asText().equals("status", ignoreCase = true) }
                    .mapNotNull { item ->
                        val to = item["toString"]?.asText() ?: return@mapNotNull null
                        at?.let { JiraStatusChange(to = to, at = it, author = author) }
                    }
            }.sortedBy { it.at }

    /**
     * The issue's Web links — Jira's remote issue links, a separate resource from the issue itself.
     *
     * Nothing in the issue payload mentions them, so a portal that reads only description, comments and
     * fields is blind to a design attached the way designers most often attach one.
     */
    fun getRemoteLinks(issueKey: String): List<JiraRemoteLink> =
        retry("getRemoteLinks") {
            parseRemoteLinks(get("/rest/api/3/issue/${issueKey.encodeUrl()}/remotelink"))
        }

    internal fun parseRemoteLinks(node: JsonNode): List<JiraRemoteLink> =
        (if (node.isArray) node.toList() else emptyList())
            .mapNotNull { link ->
                val obj = link["object"] ?: return@mapNotNull null
                val url = obj["url"]?.takeIf { it.isTextual }?.asText()?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                JiraRemoteLink(url = url, title = obj["title"]?.takeIf { it.isTextual }?.asText())
            }

    internal fun parseComments(node: JsonNode): List<JiraComment> =
        (node["comments"] ?: return emptyList())
            .map { c ->
                JiraComment(
                    author = c["author"]?.get("displayName")?.asText(),
                    created = c["created"]?.asText()?.let { parseJiraTimestamp(it) },
                    // extractAdfText does a full recursive ADF walk (handles lists, panels,
                    // nested blocks); extractCommentText only does a two-level walk and is
                    // kept for getFlagComment which only needs simple paragraph bodies.
                    text = extractAdfText(c["body"]),
                )
            }.filter { it.text.isNotBlank() }
            .reversed() // the API query uses orderBy=-created (newest first); reverse for chronological order

    /** Jira cloud timestamps look like `2026-07-14T18:02:33.123+0000` (no colon in the offset). */
    private fun parseJiraTimestamp(s: String): Instant? =
        runCatching {
            OffsetDateTime
                .parse(s)
                .toInstant()
        }.recoverCatching {
            OffsetDateTime
                .parse(
                    s,
                    DateTimeFormatter
                        .ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSZ"),
                ).toInstant()
        }.getOrNull()

    fun addComment(
        issueKey: String,
        text: String,
    ) = retry("addComment") {
        post(
            "/rest/api/3/issue/$issueKey/comment",
            mapOf(
                "body" to
                    mapOf(
                        "type" to "doc",
                        "version" to 1,
                        "content" to
                            listOf(
                                mapOf(
                                    "type" to "paragraph",
                                    "content" to listOf(mapOf("type" to "text", "text" to text)),
                                ),
                            ),
                    ),
            ),
        )
    }

    /**
     * Posts [text] as a comment that opens with a mention of [mentionAccountId] when one is given — Jira
     * renders it as @Name and notifies the person — and returns what Jira recorded: the comment's id and its
     * own `created` time, which is the clock later comments are compared against.
     */
    fun addCommentWithMention(
        issueKey: String,
        text: String,
        mentionAccountId: String?,
    ): JiraPostedComment =
        retry("addCommentWithMention") {
            parsePostedComment(post("/rest/api/3/issue/$issueKey/comment", mapOf("body" to adfMentionDoc(text, mentionAccountId))))
        }

    /** [addCommentWithMention] for a text of several lines: each keeps its own line on the issue. */
    fun addMultilineCommentWithMention(
        issueKey: String,
        text: String,
        mentionAccountId: String?,
    ): JiraPostedComment =
        retry("addMultilineCommentWithMention") {
            parsePostedComment(post("/rest/api/3/issue/$issueKey/comment", mapOf("body" to adfMentionDocMultiline(text, mentionAccountId))))
        }

    /** A comment of several lines opening with a mention of each of [mentionAccountIds] (none: no mention), as Jira recorded it. */
    fun addMultilineCommentWithMentions(
        issueKey: String,
        text: String,
        mentionAccountIds: List<String>,
    ): JiraPostedComment =
        retry("addMultilineCommentWithMentions") {
            parsePostedComment(post("/rest/api/3/issue/$issueKey/comment", mapOf("body" to adfMentionsDocMultiline(text, mentionAccountIds))))
        }

    internal fun parsePostedComment(node: JsonNode): JiraPostedComment =
        JiraPostedComment(
            id = node["id"]?.takeIf { !it.isNull }?.asText(),
            created = node["created"]?.takeIf { !it.isNull }?.asText()?.let { parseJiraTimestamp(it) },
        )

    // --- Labels ---

    fun addLabel(
        issueKey: String,
        label: String,
    ) = retry("addLabel") {
        put(
            "/rest/api/3/issue/$issueKey",
            mapOf(
                "update" to mapOf("labels" to listOf(mapOf("add" to label))),
            ),
        )
    }

    fun removeLabel(
        issueKey: String,
        label: String,
    ) = retry("removeLabel") {
        put(
            "/rest/api/3/issue/$issueKey",
            mapOf(
                "update" to mapOf("labels" to listOf(mapOf("remove" to label))),
            ),
        )
    }

    /**
     * The account of the person with [email]: the one Jira shows with that email, or — Jira hiding everyone's email, as it
     * may — the one active person its search finds, when it finds just one. Null when nobody, or nobody for sure, has it.
     * Needs the account to be allowed to browse users.
     */
    fun accountIdByEmail(email: String): String? =
        guarded("accountIdByEmail") {
            val people =
                getQuery("/rest/api/3/user/search", mapOf("query" to email.trim()))
                    .filter { it.isObject }
                    .filter { it["accountType"]?.asText() == "atlassian" && it["active"]?.asBoolean() != false }
            val shown = people.filter { parseEmail(it) != null }
            val byEmail = shown.firstOrNull { parseEmail(it).equals(email.trim(), ignoreCase = true) }
            (byEmail ?: people.singleOrNull()?.takeIf { shown.isEmpty() })?.let { parseAccountId(it) }
        }

    /** Makes the person of [accountId] [issueKey]'s assignee. Needs the account to be allowed to assign issues. */
    fun assign(
        issueKey: String,
        accountId: String,
    ) {
        guarded("assign") { put("/rest/api/3/issue/${issueKey.encodeUrl()}/assignee", mapOf("accountId" to accountId)) }
    }

    fun getProjectStatuses(projectKey: String): List<String> =
        retry("getProjectStatuses") {
            parseProjectStatuses(getList("/rest/api/3/project/$projectKey/statuses"))
        }

    /**
     * [projectKey]'s statuses for a settings page's pickers, asked once — a person waits on the answer — or why Jira did not
     * list them, in a sentence the page shows: the connection not set up, no project of that key its account sees, the
     * credentials refused, no answer ([ConnectionTrouble]). An address Cruise does not reach is said as it is
     * ([OutboundAddressRefused]).
     */
    fun projectStatuses(projectKey: String): List<String> {
        if (atlassian.route() == null) {
            val missing = TOKEN_CONNECTION.filter { credentialResolver.resolveOrNull(it.key) == null }.values.toList()
            check(missing.isEmpty()) { ConnectionTrouble.notSet(NAME, CARD, missing) + " " + OR_ATLASSIAN }
        }
        return try {
            parseProjectStatuses(getList("/rest/api/3/project/$projectKey/statuses"))
        } catch (e: OutboundAddressRefused) {
            throw e
        } catch (e: Exception) {
            val why =
                if (ConnectionTrouble.statusOf(e) == NOT_FOUND) {
                    "Jira has no project $projectKey that its account can see: pick one of the projects it lists, or check the key."
                } else {
                    ConnectionTrouble.of(NAME, CARD, e, ownAddress = true)
                }
            throw IllegalStateException(why, e)
        }
    }

    /**
     * Every label defined in this Jira instance, in its own order. Paginated: this instance has ~600 and the
     * endpoint caps a page, so the pages are walked. Capped at [MAX_LABEL_PAGES] so a runaway instance cannot
     * turn a settings picker into an unbounded crawl.
     */
    fun getLabels(): List<String> =
        retry("getLabels") {
            val all = mutableListOf<String>()
            var startAt = 0
            repeat(MAX_LABEL_PAGES) {
                val node = get("/rest/api/3/label?startAt=$startAt&maxResults=$LABEL_PAGE_SIZE")
                val page = parseLabelValues(node)
                all += page
                if (node["isLast"]?.asBoolean() == true || page.isEmpty()) return@retry all
                startAt += LABEL_PAGE_SIZE
            }
            logger.warn { "Jira has more than ${MAX_LABEL_PAGES * LABEL_PAGE_SIZE} labels — the picker lists the first of them" }
            all
        }

    fun getProjectIssueTypes(projectKey: String): List<String> =
        retry("getProjectIssueTypes") {
            parseProjectIssueTypes(getList("/rest/api/3/project/$projectKey/statuses"))
        }

    /**
     * Every field ON THIS ISSUE with its id, label and current value — `?expand=names` returns the
     * label map alongside the values, which is the only view that shows fields filled in after
     * creation. create-meta lists a PROJECT's fields instead, which leaves out the tabs
     * people actually hunt for ("Technical details" and its neighbours).
     */
    fun getIssueFields(issueKey: String): JiraIssueFields =
        retry("getIssueFields") {
            parseIssueFields(get("/rest/api/3/issue/${issueKey.encodeUrl()}?expand=names"))
        }

    /** All Jira projects visible to the service account (for the settings project picker). */
    fun getProjects(): List<JiraProjectInfo> =
        retry("getProjects") {
            getList("/rest/api/3/project").mapNotNull { node ->
                val key = node["key"]?.asText() ?: return@mapNotNull null
                JiraProjectInfo(key = key, name = node["name"]?.asText() ?: key)
            }
        }

    // --- Attachments ---

    fun addAttachment(
        issueKey: String,
        fileName: String,
        content: ByteArray,
    ) = retry("addAttachment") {
        val target = target()
        val boundary = "----Boundary${System.currentTimeMillis()}"
        val body = buildMultipartBody(boundary, fileName, content)

        restClient
            .post()
            .uri(target.url("/rest/api/3/issue/$issueKey/attachments"))
            .headers { headers ->
                target.authorize(headers)
                headers.set("X-Atlassian-Token", "no-check")
                headers.contentType = MediaType.parseMediaType("multipart/form-data; boundary=$boundary")
            }.body(body)
            .retrieve()
            .body(String::class.java)
    }

    private fun buildMultipartBody(
        boundary: String,
        fileName: String,
        content: ByteArray,
    ): ByteArray {
        val header = "--$boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"$fileName\"\r\nContent-Type: text/markdown\r\n\r\n"
        val footer = "\r\n--$boundary--\r\n"
        return header.toByteArray() + content + footer.toByteArray()
    }

    // --- Health ---

    /**
     * Jira's connection check, as the open project uses it. Returns when Jira accepts the account; throws
     * [ConnectionCheckFailed] with why not — a value that is not set, an account Jira refuses, a Jira that does not answer —
     * in a sentence that says what to do ([ConnectionTrouble]). An address Cruise does not reach is said as it is
     * ([OutboundAddressRefused]).
     */
    fun check() {
        try {
            if (atlassian.route() == null) {
                val missing = TOKEN_CONNECTION.filter { credentialResolver.resolveOrNull(it.key) == null }.values.toList()
                if (missing.isNotEmpty()) throw ConnectionCheckFailed(ConnectionTrouble.notSet(NAME, CARD, missing) + " " + OR_ATLASSIAN)
            }
            get("/rest/api/3/myself")
        } catch (e: OutboundAddressRefused) {
            throw e
        } catch (e: ConnectionCheckFailed) {
            throw e
        } catch (e: Exception) {
            throw ConnectionCheckFailed(ConnectionTrouble.of(NAME, CARD, e, ownAddress = true), e)
        }
    }

    /** Whether Jira answers ([check]), for a caller that needs no reason. */
    fun checkHealth(): Boolean =
        try {
            check()
            true
        } catch (e: OutboundAddressRefused) {
            throw e
        } catch (_: Exception) {
            false
        }

    /** Whether a person's own [email] and API [token] open the site — on the site itself, however the portal reaches Jira. */
    fun checkHealthWithCredentials(
        email: String,
        token: String,
    ): Boolean {
        val body =
            restClient
                .get()
                .uri(baseUrl() + "/rest/api/3/myself")
                .headers {
                    it.setBasicAuth(email, token)
                    it.contentType = MediaType.APPLICATION_JSON
                }.retrieve()
                .body(String::class.java)
        return body != null
    }

    // --- HTTP helpers ---

    private fun get(path: String): JsonNode {
        val target = target()
        val body =
            restClient
                .get()
                .uri(target.url(path))
                .headers(target.json)
                .retrieve()
                .body(String::class.java)
        return objectMapper.readTree(body)
    }

    /**
     * GET [path] with [query], each value encoded once: a string address is encoded again on its way out, which would turn an
     * email's `+` into `%252B` — or, left as it is, into a space on Jira's side.
     */
    private fun getQuery(
        path: String,
        query: Map<String, String>,
    ): List<JsonNode> {
        val target = target()
        val uri = URI.create(target.url(path) + query.entries.joinToString("&", prefix = "?") { (name, value) -> "$name=${value.encodeUrl()}" })
        val body =
            restClient
                .get()
                .uri(uri)
                .headers(target.json)
                .retrieve()
                .body(String::class.java)
        val tree = objectMapper.readTree(body)
        return if (tree.isArray) tree.toList() else listOf(tree)
    }

    private fun getList(path: String): List<JsonNode> {
        val tree = get(path)
        return if (tree.isArray) tree.toList() else listOf(tree)
    }

    private fun post(
        path: String,
        payload: Any,
    ): JsonNode {
        val target = target()
        val body =
            restClient
                .post()
                .uri(target.url(path))
                .headers(target.json)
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
        val target = target()
        val body =
            restClient
                .put()
                .uri(target.url(path))
                .headers(target.json)
                .contentType(MediaType.APPLICATION_JSON)
                .body(payload)
                .retrieve()
                .body(String::class.java)
        return objectMapper.readTree(body ?: "{}")
    }

    /**
     * [retry] inside the Jira circuit breaker of the organization the call is made for ([OrganizationCircuitBreakers]): the
     * breaker sees one call, whatever its retries, and while it is open the call is refused before anything is sent.
     */
    private fun <T> guarded(
        operation: String,
        block: () -> T,
    ): T = breakers.call(OrganizationCircuitBreakers.JIRA) { retry(operation, block) }

    private fun <T> retry(
        operation: String,
        block: () -> T,
    ): T =
        sources.jira().retry.let { policy ->
            RetryHelper.withRetry(service = "Jira", maxAttempts = policy.attempts, delayMs = policy.delayMs) {
                try {
                    block()
                } catch (e: RestClientResponseException) {
                    throw JiraApiException("$operation failed (${e.statusCode}): ${e.responseBodyAsString}", e)
                }
            }
        }

    private fun JsonNode.toJiraIssue(): JiraIssue {
        val fields = this["fields"]
        val ids = sources.jira().fields
        val isFlagged = fields[ids.flagged]?.any { it["value"]?.asText() == "Impediment" } ?: false
        val issueKey = this["key"].asText()
        val qa = parseUsers(fields[ids.qa])
        // The PO field's people; null while the organization names no PO field, when the reporter stands for them.
        val productOwners = ids.po.takeIf { it.isNotBlank() }?.let { parseUsers(fields[it]) }
        return JiraIssue(
            key = issueKey,
            summary = fields["summary"]?.asText() ?: "",
            status = fields["status"]?.get("name")?.asText() ?: "",
            issueType = fields["issuetype"]?.get("name")?.asText() ?: "",
            assignee = fields["assignee"]?.get("displayName")?.asText(),
            assigneeEmail = fields["assignee"]?.get("emailAddress")?.asText(),
            assigneeAccountId = parseAccountId(fields["assignee"]),
            reporterAccountId = parseAccountId(fields["reporter"]),
            reporterEmail = fields["reporter"]?.get("emailAddress")?.asText(),
            qaUsers = qa.mapNotNull { it["displayName"]?.asText() },
            qaEmails = qa.mapNotNull { parseEmail(it) },
            qaAccountIds = qa.mapNotNull { user -> parseAccountId(user)?.takeIf { it.isNotBlank() } },
            productOwnerEmails = productOwners?.mapNotNull { parseEmail(it) } ?: listOfNotNull(parseEmail(fields["reporter"])),
            productOwnerAccountIds =
                productOwners?.mapNotNull { user -> parseAccountId(user)?.takeIf { it.isNotBlank() } }
                    ?: listOfNotNull(parseAccountId(fields["reporter"])?.takeIf { it.isNotBlank() }),
            score = fields[ids.score]?.let { if (it.isNull) null else it.asDouble() },
            flagged = isFlagged,
            flagComment = if (isFlagged) getFlagComment(issueKey) else null,
            parentKey = fields["parent"]?.get("key")?.asText(),
            fixVersions = (fields["fixVersions"] ?: emptyList<JsonNode>()).map { it["name"].asText() },
            migrationConfigChanges = extractAdfText(fields[ids.migrationConfig]).ifBlank { null },
            subtasks = (fields["subtasks"] ?: emptyList<JsonNode>()).map { it["key"].asText() },
            timeSpentSeconds = fields["timespent"]?.let { if (it.isNull) null else it.asLong() },
            aggregateTimeSpentSeconds = fields["aggregatetimespent"]?.let { if (it.isNull) null else it.asLong() },
            labels = parseLabels(fields),
            affectedProducts =
                (fields[ids.affectedProducts] ?: emptyList<JsonNode>())
                    .mapNotNull { it["value"]?.asText() }
                    .filter { it != "None" },
            affectedProjects =
                (fields[ids.affectedProjects] ?: emptyList<JsonNode>())
                    .mapNotNull { it["value"]?.asText() }
                    .filter { it != "None" },
            customFields =
                mapOf(
                    ids.qa to fields[ids.qa],
                    ids.score to fields[ids.score],
                    ids.flagged to fields[ids.flagged],
                ),
            testServer = parseTestServer(fields[ids.testServer]),
            description = parseDescription(fields["description"]),
            statusCategory = parseStatusCategory(fields),
        )
    }

    private fun String.encodeUrl(): String = URLEncoder.encode(this, "UTF-8")

    companion object {
        /** Jira, as a sentence names it — and the card of its values. */
        private const val NAME = "Jira"
        private const val CARD = "Jira"

        /** What a connection by an account's token needs set, in the page's words. */
        private val TOKEN_CONNECTION =
            linkedMapOf(
                IntegrationKeys.JIRA_URL to "its address",
                IntegrationKeys.JIRA_EMAIL to "the account's email",
                IntegrationKeys.JIRA_TOKEN to "the account's API token",
            )

        /** The other way to connect Jira, said after what a token's connection misses. */
        private const val OR_ATLASSIAN = "Or connect with Atlassian on the same card."

        /** Jira's answer to a project its account does not see — or that does not exist. */
        private const val NOT_FOUND = 404

        /** Comments one page asks for — Jira's own maximum. */
        private const val COMMENT_PAGE = 100

        /** Pages read at most: 10,000 comments, a guard against a Jira that keeps answering, not a limit anybody meets. */
        private const val MAX_COMMENT_PAGES = 100

        /**
         * Quotes a value for JQL. Mandatory for anything interpolated into a query: an unquoted project key
         * that collides with a JQL keyword (`SET`, `AND`, `IN`, …) makes Jira reject the whole query with 400,
         * and a value containing a quote would break it outright.
         */
        fun jqlValue(value: String): String = "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

        fun adfDoc(text: String): Map<String, Any> =
            mapOf(
                "type" to "doc",
                "version" to 1,
                "content" to
                    listOf(
                        mapOf(
                            "type" to "paragraph",
                            "content" to listOf(mapOf("type" to "text", "text" to text)),
                        ),
                    ),
            )

        /**
         * A one-paragraph ADF doc that starts with a mention when [mentionAccountId] is given, followed by
         * [text] (with a leading space, so the name and the text do not run together). Without an account
         * id it is plain [adfDoc].
         */
        fun adfMentionDoc(
            text: String,
            mentionAccountId: String?,
        ): Map<String, Any> {
            if (mentionAccountId.isNullOrBlank()) return adfDoc(text)
            return mapOf(
                "type" to "doc",
                "version" to 1,
                "content" to
                    listOf(
                        mapOf(
                            "type" to "paragraph",
                            "content" to
                                listOf(
                                    mapOf("type" to "mention", "attrs" to mapOf("id" to mentionAccountId)),
                                    mapOf("type" to "text", "text" to " $text"),
                                ),
                        ),
                    ),
            )
        }

        /**
         * [adfDocMultiline] opening with a mention of [mentionAccountId] when one is given: the person is named — and notified —
         * at the start of the first paragraph, and the text keeps its line breaks. Without an account id it is [adfDocMultiline].
         */
        fun adfMentionDocMultiline(
            text: String,
            mentionAccountId: String?,
        ): Map<String, Any> = adfMentionsDocMultiline(text, listOfNotNull(mentionAccountId))

        /** [adfDocMultiline] opening with a mention of each of [mentionAccountIds], a space after each; none given, it is [adfDocMultiline]. */
        fun adfMentionsDocMultiline(
            text: String,
            mentionAccountIds: List<String>,
        ): Map<String, Any> {
            val doc = adfDocMultiline(text)
            val ids = mentionAccountIds.filter { it.isNotBlank() }
            if (ids.isEmpty()) return doc
            @Suppress("UNCHECKED_CAST")
            val paragraphs = doc["content"] as List<Map<String, Any>>
            val first = paragraphs.first()

            @Suppress("UNCHECKED_CAST")
            val inner = first["content"] as? List<Map<String, Any>> ?: emptyList()
            val mentions = ids.flatMap { listOf(mapOf("type" to "mention", "attrs" to mapOf("id" to it)), mapOf("type" to "text", "text" to " ")) }
            return doc + ("content" to listOf(first + ("content" to mentions + inner)) + paragraphs.drop(1))
        }

        /** The `accountId` of a Jira user node (assignee, reporter); null for an absent or JSON-null node. */
        internal fun parseAccountId(node: JsonNode?): String? = node?.takeIf { !it.isNull }?.get("accountId")?.asText()

        /** The email Jira shows on a user node; null when it hides it, as it may for anyone. */
        internal fun parseEmail(node: JsonNode?): String? =
            node
                ?.get("emailAddress")
                ?.takeIf { it.isTextual }
                ?.asText()
                ?.trim()
                ?.takeIf { it.isNotEmpty() }

        /** The users a user picker holds: each of a multi-user picker's, a single user picker's one; none when it is empty. */
        internal fun parseUsers(node: JsonNode?): List<JsonNode> =
            when {
                node == null -> emptyList()
                node.isArray -> node.filter { it.isObject }
                node.isObject -> listOf(node)
                else -> emptyList()
            }

        /**
         * ADF doc that preserves structure: blank lines → separate paragraphs, single newlines →
         * hardBreak nodes. Avoids the run-on block that [adfDoc] produces for multi-line briefs.
         */
        fun adfDocMultiline(text: String): Map<String, Any> {
            val blocks =
                text
                    .split(Regex("\\n[ \\t]*\\n"))
                    .map { it.trim('\n') }
                    .filter { it.isNotBlank() }
            val paragraphs =
                blocks.map { block ->
                    val inner = mutableListOf<Map<String, Any>>()
                    block.split("\n").forEachIndexed { i, line ->
                        if (i > 0) inner.add(mapOf("type" to "hardBreak"))
                        if (line.isNotEmpty()) inner.add(mapOf("type" to "text", "text" to line))
                    }
                    mapOf("type" to "paragraph", "content" to inner)
                }
            val content = paragraphs.ifEmpty { listOf(mapOf("type" to "paragraph")) }
            return mapOf("type" to "doc", "version" to 1, "content" to content)
        }

        /**
         * Reads the "Test server" custom field, supporting both a single-select option
         * node (`{"value": "..."}`) and a plain text node. Blank/absent -> null.
         */
        internal fun parseTestServer(node: JsonNode?): String? =
            when {
                node == null || node.isNull -> null
                node.has("value") -> node["value"].asText()
                node.isTextual -> node.asText()
                else -> null
            }?.ifBlank { null }

        /**
         * Recursively extracts plain text from an Atlassian Document Format (ADF) node.
         * Jira REST API v3 returns rich-text fields as ADF objects (not strings), so calling
         * `asText()` directly yields "". Walks `content` arrays of arbitrary depth and
         * concatenates every `text` leaf.
         */
        internal fun extractAdfText(node: JsonNode?): String {
            if (node == null || node.isNull) return ""
            if (node.isTextual) return node.asText()
            val sb = StringBuilder()
            walkAdf(node, sb)
            return sb.toString().trim()
        }

        /**
         * Flattens ADF, keeping the addresses links point at.
         *
         * Text alone loses them twice over. A hyperlink keeps its label and drops its `href`, so "see the
         * mock" reaches the agent with nowhere to look. A smart link — which is what Jira turns a pasted
         * URL into — has no text node at all and would flatten to nothing, so a ticket whose design was
         * pasted straight in read as a ticket with no design.
         */
        private fun walkAdf(
            node: JsonNode,
            sb: StringBuilder,
        ) {
            when {
                node.isTextual -> sb.append(node.asText()).append(' ')
                node.isObject -> {
                    cardUrl(node)?.let { sb.append(it).append(' ') }
                    node["text"]?.takeIf { it.isTextual }?.let { text ->
                        sb.append(text.asText()).append(' ')
                        // Only when it adds something: a bare URL is often its own label.
                        linkHref(node)?.takeUnless { it == text.asText() }?.let { sb.append('(').append(it).append(") ") }
                    }
                    node["content"]?.let { walkAdf(it, sb) }
                }
                node.isArray -> node.forEach { walkAdf(it, sb) }
            }
        }

        /** A card node IS a link — inline, block or embed; its URL is the whole of its content. */
        private fun cardUrl(node: JsonNode): String? =
            node["type"]
                ?.asText()
                ?.takeIf { it in setOf("inlineCard", "blockCard", "embedCard") }
                ?.let { node["attrs"]?.get("url")?.takeIf { u -> u.isTextual }?.asText() }

        private fun linkHref(node: JsonNode): String? =
            node["marks"]
                ?.firstOrNull { it["type"]?.asText() == "link" }
                ?.get("attrs")
                ?.get("href")
                ?.takeIf { it.isTextual }
                ?.asText()

        /** Flattens the Jira `description` (ADF or plain text) to text; blank/absent -> null. */
        internal fun parseDescription(node: JsonNode?): String? = extractAdfText(node).ifBlank { null }

        /**
         * The requested fields of an issue response as id → flattened text, in the requested order, blanks
         * dropped. Ids are trimmed on both sides — the map they come from is hand-typed in a setting.
         */
        internal fun parseContextFields(
            node: JsonNode?,
            fieldIds: List<String>,
        ): Map<String, String> {
            val fields = node?.get("fields") ?: return emptyMap()
            return fieldIds
                .map { it.trim() }
                .mapNotNull { id ->
                    val text = contextFieldText(fields[id])
                    if (text.isBlank()) null else id to text
                }.toMap()
        }

        /**
         * Any Jira field value as plain text: ADF rich text, plain strings, numbers, select options,
         * users, versions/components, and arrays of any of those. An unrecognised object shape yields ""
         * (dropped upstream) rather than a JSON dump the agent would have to wade through.
         */
        internal fun contextFieldText(node: JsonNode?): String =
            when {
                node == null || node.isNull -> ""
                node.isTextual -> node.asText().trim()
                node.isNumber || node.isBoolean -> node.asText()
                node.isArray -> node.map { contextFieldText(it) }.filter { it.isNotBlank() }.joinToString(", ")
                node.isObject ->
                    when {
                        // ADF rich text — the shape every multi-line "tab" field actually has.
                        node.has("content") || node["type"]?.asText() == "doc" -> extractAdfText(node)
                        node.has("value") -> node["value"].asText().trim()
                        node.has("displayName") -> node["displayName"].asText().trim()
                        node.has("name") -> node["name"].asText().trim()
                        else -> ""
                    }
                else -> ""
            }

        private const val LABEL_PAGE_SIZE = 1000
        private const val MAX_LABEL_PAGES = 20

        /** The instance's label list from `/rest/api/3/label` (`values`), blanks dropped. */
        internal fun parseLabelValues(node: JsonNode?): List<String> =
            (node?.get("values") ?: return emptyList())
                .mapNotNull { it.asText(null) }
                .map { it.trim() }
                .filter { it.isNotEmpty() }

        /** The issue's labels from its `fields` node, verbatim minus blanks; empty when it has none. */
        internal fun parseLabels(fields: JsonNode?): List<String> =
            (fields?.get("labels") ?: return emptyList())
                .mapNotNull { it.asText(null) }
                .map { it.trim() }
                .filter { it.isNotEmpty() }

        /** The key of the category Jira files the issue's status under (`new`, `indeterminate`, `done`); null when absent. */
        internal fun parseStatusCategory(fields: JsonNode?): String? =
            fields
                ?.get("status")
                ?.get("statusCategory")
                ?.get("key")
                ?.asText(null)
                ?.trim()
                ?.takeIf { it.isNotEmpty() }

        /** Flattens GET /project/{key}/statuses (statuses grouped per issue type) -> distinct, sorted status names. */
        internal fun parseProjectStatuses(issueTypeNodes: List<JsonNode>): List<String> =
            issueTypeNodes
                .flatMap { it["statuses"]?.toList() ?: emptyList() }
                .mapNotNull { it["name"]?.asText()?.takeIf { n -> n.isNotBlank() } }
                .distinctBy { it.lowercase() }
                .sorted()

        /** GET /project/{key}/statuses groups by issue type — the node `name`s are the issue types. */
        internal fun parseProjectIssueTypes(issueTypeNodes: List<JsonNode>): List<String> =
            issueTypeNodes
                .mapNotNull { it["name"]?.asText()?.takeIf { n -> n.isNotBlank() } }
                .distinctBy { it.lowercase() }
                .sorted()

        /**
         * The `names` + `fields` pair of an `?expand=names` issue read, as one list. Every field the
         * issue HAS is present — including the ones with nothing in them, because an empty field still
         * has the id somebody is here to look up.
         */
        internal fun parseIssueFields(node: JsonNode?): JiraIssueFields {
            val names = node?.get("names") ?: return JiraIssueFields(key = "", summary = null, fields = emptyList())
            val values = node["fields"]
            val fields =
                names
                    .fieldNames()
                    .asSequence()
                    .map { id ->
                        val text = contextFieldText(values?.get(id))
                        JiraIssueField(
                            id = id,
                            name = names[id]?.asText() ?: id,
                            custom = id.startsWith("customfield_"),
                            hasValue = text.isNotBlank(),
                            preview = text.takeIf { it.isNotBlank() }?.let { if (it.length > 300) it.take(300) + "…" else it },
                        )
                    }.sortedBy { it.name.lowercase() }
                    .toList()
            return JiraIssueFields(
                key = node["key"]?.asText() ?: "",
                summary = values?.get("summary")?.takeUnless { it.isNull }?.asText(),
                fields = fields,
            )
        }

        fun buildCreateIssuePayload(
            projectKey: String,
            summary: String,
            description: String,
            issueType: String,
            extraFields: Map<String, Any?>,
        ): Map<String, Any?> {
            val fields =
                linkedMapOf<String, Any?>(
                    "project" to mapOf("key" to projectKey),
                    "summary" to summary,
                    "issuetype" to mapOf("name" to issueType),
                    "description" to adfDocMultiline(description),
                )
            fields.putAll(extraFields)
            return mapOf("fields" to fields)
        }
    }
}
