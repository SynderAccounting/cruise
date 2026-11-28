package com.synder.cruise.sources

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * The example organization's connector settings ([ExampleSources]) — what every test starts from — as the connectors read
 * them: each section parses into the values its file holds, and is stored exactly as a save would store it.
 */
class ExampleSourcesTest {
    private val sources = canonicalSourceSettings()

    @Test
    fun `the example has every connector setting`() {
        assertThat(ExampleSources.values.keys).containsExactlyInAnyOrderElementsOf(SourceSettingKeys.ALL)
    }

    @Test
    fun `the Jira connector reads its fields, comments and limits`() {
        val jira = sources.jira()

        assertThat(jira.fields).isEqualTo(
            JiraFieldIds(
                qa = "customfield_10001",
                score = "customfield_10002",
                flagged = "customfield_10003",
                affectedProducts = "customfield_10004",
                affectedProjects = "customfield_10005",
                testServer = "customfield_10006",
                teamEffort = "customfield_10007",
                migrationConfig = "customfield_10008",
            ),
        )
        assertThat(jira.comments).isEqualTo(JiraCommentReads(phaseContext = 20, clarification = 20, reworkTriage = 50, qaRework = 50, qaBugfix = 10))
        assertThat(jira.images).isEqualTo(AttachmentLimits(maxCount = 10, maxBytes = 10L * 1024 * 1024))
        assertThat(jira.retry).isEqualTo(RetryPolicy(attempts = 3, delayMs = 1500))
    }

    @Test
    fun `the GitHub connector talks to github com`() {
        val git = sources.git()

        assertThat(git.apiUrl).isEqualTo("https://api.github.com")
        assertThat(git.graphqlUrl).isEqualTo("https://api.github.com/graphql")
        assertThat(git.cloneUrlOf("acme", "core")).isEqualTo("https://github.com/acme/core.git")
        assertThat(git.agentCloneUrlOf("acme", "core")).isEqualTo("git@github.com:acme/core.git")
        assertThat(git.retry).isEqualTo(RetryPolicy(attempts = 3, delayMs = 1000))
    }

    @Test
    fun `the Figma connector has its pace and its limits`() {
        val figma = sources.figma()

        assertThat(figma.apiUrl).isEqualTo("https://api.figma.com")
        assertThat(figma.pace).isEqualTo(FigmaPace(intervalMs = 6_000, retries = 2, maxRetryWaitMs = 120_000, defaultRetryWaitMs = 30_000))
        assertThat(figma.render).isEqualTo(FigmaRenderLimits(nodesPerCall = 10, framesPerTask = 6))
        assertThat(figma.outline).isEqualTo(OutlineLimits(maxDepth = 6, maxLines = 200))
        assertThat(figma.cache).isEqualTo(DesignCacheLimits(ttlMinutes = 30, maxEntries = 200))
    }

    @Test
    fun `the collector is off and has its limits and its link rules`() {
        val collector = sources.collector()

        assertThat(collector.enabled).isFalse()
        assertThat(collector.collectOnPhaseStart).isFalse()
        assertThat(collector.threads).isEqualTo(1)
        assertThat(collector.keepDaysAfterDone).isEqualTo(30)
        assertThat(collector.jira).isEqualTo(
            CollectorJiraLimits(attachments = AttachmentLimits(maxCount = 100, maxBytes = 50L * 1024 * 1024), linkedIssues = 20),
        )
        assertThat(collector.figma).isEqualTo(CollectorFigmaLimits(links = 8, screensPerLink = 12, screensPerRender = 4))
        assertThat(collector.requests).isEqualTo(SourceRequestLimits(perExecution = 20))
        assertThat(collector.requests.refreshes).isEqualTo(2)
        assertThat(collector.links).containsExactly(
            LinkRule(kind = "jira", match = """/browse/([A-Z][A-Z0-9]+-\d+)"""),
            LinkRule(kind = "figma", match = """https?://(?:www\.)?figma\.com/(?:file|design|proto)/([A-Za-z0-9]{10,})"""),
        )
    }

    @Test
    fun `every value of the example is stored exactly as a save would store it`() {
        ExampleSources.values.forEach { (key, json) -> assertThat(sources.validate(key, json)).`as`(key).isEqualTo(json) }
    }

    @Test
    fun `the Confluence connector is off and reads one site`() {
        val confluence = sources.confluenceSection()!!

        assertThat(sources.confluence()).isNull()
        assertThat(confluence.siteUrl).isEqualTo("https://acme.atlassian.net")
        assertThat(confluence.apiUrl).isEqualTo("https://acme.atlassian.net")
        assertThat(confluence.pagesPerSnapshot).isEqualTo(10)
        assertThat(confluence.images).isEqualTo(AttachmentLimits(maxCount = 20, maxBytes = 10L * 1024 * 1024))
        assertThat(confluence.fileChars).isEqualTo(400_000)
        assertThat(confluence.retry).isEqualTo(RetryPolicy(attempts = 3, delayMs = 1000))
    }

    @Test
    fun `the data API connector is off and holds its calls as recipes`() {
        val dataApi = sources.dataApiSection()!!

        assertThat(sources.dataApi()).isNull()
        assertThat(dataApi.apiUrl).isEqualTo("https://data.example.com/api")
        assertThat(dataApi.recipes.keys).containsExactly("job", "account")
        assertThat(
            dataApi.recipes
                .getValue("job")
                .steps
                .map { it.call },
        ).containsExactly(
            "GET /jobs/{id}",
            "GET /jobs/{id}/logs",
            "GET /jobs/{id}/ruleExecutions",
            "GET /jobs/{id}/cachedRecords",
            "GET /importedRecords",
            "GET /companies/{job.company.id}/account",
        )
        assertThat(dataApi.recipes.getValue("job").follow).containsExactly(RecipeFollow("account", "{account.id}"))
        assertThat(
            dataApi.recipes
                .getValue("account")
                .steps
                .last()
                .each,
        ).isEqualTo(RecipeEach("providers.companies", 10))
        assertThat(dataApi.recipes.mapValues { it.value.preload }).isEqualTo(mapOf("job" to 30, "account" to 10))
        assertThat(dataApi.render).isEqualTo(RenderLimits(3000, 200, 400_000, listOf("txnType", "name", "displayName", "title")))
    }

    @Test
    fun `the links of the data API find jobs and accounts in every shape a link to them takes`() {
        val links = sources.dataApiSection()!!.links

        fun found(url: String) = links.firstNotNullOfOrNull { link -> link.regex.find(url)?.let { link.recipe to it.groupValues[1] } }

        assertThat(found("https://app.example.com/job/show/700100200")).isEqualTo("job" to "700100200")
        assertThat(found("https://app.example.com/accounts/within/300400?redirectUrl=%2Fjob%2Fshow%2F700100200"))
            .isEqualTo("job" to "700100200")
        assertThat(found("https://app.example.com/accounts/within/300400?redirectUrl=/accounts/view/99"))
            .isEqualTo("account" to "99")
        assertThat(found("https://app.example.com/accounts/view/300400")).isEqualTo("account" to "300400")
        assertThat(found("https://app.example.com/accounts/within/300400")).isEqualTo("account" to "300400")
        assertThat(found("https://app.example.com/settings")).isNull()
    }

    @Test
    fun `the CloudWatch connector is off and queries a job's logs within the job's window`() {
        val cloudwatch = sources.cloudwatchSection()!!

        assertThat(sources.cloudwatch()).isNull()
        assertThat(cloudwatch.region).isEqualTo("us-west-2")
        assertThat(cloudwatch.logs.keys).containsExactly("job-logs", "job-rollback-logs")
        val logs = cloudwatch.logs.getValue("job-logs")
        assertThat(logs.logGroup).isEqualTo("app-worker")
        assertThat(logs.query).contains("filter strcontains(@message, '{id}')").contains("limit {limit}")
        assertThat(logs.window).isEqualTo(LogWindow("/jobs/{id}", "job.start", "job.end", padSeconds = 1, openMinutes = 15))
        assertThat(cloudwatch.limits).isEqualTo(LogLimits(15, 1000, 100_000, 2_000_000, 60, 10))
        assertThat(cloudwatch.masks).hasSize(6)
    }

    @Test
    fun `the masks hide tokens, keys, passwords and emails`() {
        val masks = sources.cloudwatchSection()!!.masks

        fun masked(line: String) = masks.fold(line) { text, mask -> mask.regex.replace(text, mask.replace) }

        assertThat(masked("Authorization: Bearer abcdefghijklmnop")).isEqualTo("Authorization: Bearer <secret>")
        assertThat(masked("key sk_live_abcdef123456 used")).isEqualTo("key sk_live_<secret> used")
        assertThat(
            masked("""{"access_token":"x1y2z3","user":"kate@example.com"}"""),
        ).isEqualTo("""{"access_token":"<secret>","user":"k***@example.com"}""")
        assertThat(masked("jwt eyJhbGciOiJIUzI1.eyJzdWIiOiIxMjM0.SflKxwRJSMeKKF2QT4f")).isEqualTo("jwt <jwt>")
    }

    @Test
    fun `the phases read the Jira excerpt`() {
        assertThat(sources.phases()).isEqualTo(PhaseReadingConfig(read = "off", waitSeconds = 300))
    }
}
