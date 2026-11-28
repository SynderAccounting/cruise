package com.synder.cruise.sources.collector

import com.fasterxml.jackson.databind.JsonNode
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.domain.DeliveryAgent
import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.ExecutionKind
import com.synder.cruise.delivery.domain.ExecutionState
import com.synder.cruise.delivery.domain.PhaseExecution
import com.synder.cruise.delivery.repository.DeliveryAgentRepository
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.delivery.repository.PhaseExecutionRepository
import com.synder.cruise.integration.cloudwatch.CloudWatchLogsReader
import com.synder.cruise.integration.confluence.ConfluenceClient
import com.synder.cruise.integration.dataapi.DataApiClient
import com.synder.cruise.integration.figma.FigmaClient
import com.synder.cruise.integration.github.GitHubClient
import com.synder.cruise.integration.jira.JiraClient
import com.synder.cruise.shared.jpa.BaseEntity
import com.synder.cruise.sources.ExampleSources
import com.synder.cruise.sources.SourceSettings
import com.synder.cruise.sources.collector.domain.SnapshotStatus
import com.synder.cruise.sources.collector.domain.SourceItem
import com.synder.cruise.sources.collector.domain.SourceSnapshot
import com.synder.cruise.sources.collector.repository.SourceItemRepository
import com.synder.cruise.sources.collector.repository.SourceSnapshotRepository
import com.synder.cruise.sources.render.JsonMarkdown
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.nio.file.Path
import java.time.Duration
import java.time.Instant
import java.util.Optional
import java.util.UUID
import org.mockito.Mockito
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.SimpleTransactionStatus

/*
 * Fakes for the collector's tests: repositories that keep rows in a list, and Jira, GitHub and the settings answering from
 * maps — every one a Mockito mock with a default answer, so no test ever stubs a call it does not make.
 */

internal fun <T : BaseEntity> T.withId(id: UUID = UUID.randomUUID()): T =
    also {
        BaseEntity::class.java
            .getDeclaredField("id")
            .apply { isAccessible = true }
            .set(it, id)
    }

internal fun task(
    key: String = "ACME-1",
    repos: List<String> = listOf("core"),
): DeliveryTask {
    val task = DeliveryTask(issueKey = key, summary = "Export invoices").withId()
    repos.forEach { task.repoTargets.add(DeliveryRepoTarget(taskId = task.id!!, repo = it, branch = "feature/$key")) }
    task.assigneeEmail = "kate@acme.example"
    return task
}

/** The portal's delivery settings: [values] by key, the caller's default for anything else. */
internal fun deliverySettings(values: Map<String, String>): DeliverySettingsResolver =
    Mockito.mock(DeliverySettingsResolver::class.java) { call ->
        when (call.method.name) {
            "getString" -> values[call.arguments[0]] ?: call.arguments[1]
            else -> null
        }
    }

internal fun deliverySettings(base: Path) =
    deliverySettings(
        mapOf(
            DeliverySettingKeys.REPOS_BASE_PATH to base.toString(),
            DeliverySettingKeys.GITHUB_ORG to "acme-org",
            DeliverySettingKeys.BASE_BRANCH to "production",
        ),
    )

/** source_snapshots as a list. */
internal class FakeSnapshots {
    val rows = mutableListOf<SourceSnapshot>()

    /** What the retention query finds; the test says which. */
    var expired: List<SourceSnapshot> = emptyList()

    /** What `countByTaskIdAndTriggerAndRequestedByAndQueuedAtAfter` answers; the test says how many a run has used. */
    var refreshesUsed: Long = 0

    /** Every call to `countByTaskIdAndTriggerAndRequestedByAndQueuedAtAfter`, args in order — what a cap is checked against. */
    val refreshCounts = mutableListOf<List<Any?>>()

    /** Makes the next insert lose a race, as the unique index would. */
    var raceOnInsert: (() -> Unit)? = null

    val repository: SourceSnapshotRepository =
        Mockito.mock(SourceSnapshotRepository::class.java) { call ->
            val args = call.arguments
            when (call.method.name) {
                "findFirstByTaskIdAndStatusIn" ->
                    rows.filter { it.taskId == args[0] && it.status in (args[1] as Collection<*>) }.maxByOrNull { it.number }
                "findFirstByTaskIdOrderByNumberDesc" -> rows.filter { it.taskId == args[0] }.maxByOrNull { it.number }
                "findFirstByTaskIdAndStatusInOrderByNumberDesc" ->
                    rows.filter { it.taskId == args[0] && it.status in (args[1] as Collection<*>) }.maxByOrNull { it.number }
                "findByTaskIdOrderByNumberDesc" -> rows.filter { it.taskId == args[0] }.sortedByDescending { it.number }
                "findByTaskIdAndNumber" -> rows.find { it.taskId == args[0] && it.number == args[1] }
                "countByTaskIdAndTriggerAndRequestedByAndQueuedAtAfter" -> {
                    refreshCounts += args.toList()
                    refreshesUsed
                }
                "findByStatusIn" -> rows.filter { it.status in (args[0] as Collection<*>) }
                "lastNumber" -> rows.filter { it.taskId == args[0] }.maxOfOrNull { it.number } ?: 0
                "findById" -> Optional.ofNullable(rows.find { it.id == args[0] })
                "save", "saveAndFlush" -> {
                    val snapshot = args[0] as SourceSnapshot
                    raceOnInsert?.takeIf { snapshot.id == null }?.let {
                        raceOnInsert = null
                        it()
                        throw DataIntegrityViolationException("uq_source_snapshots_active")
                    }
                    if (snapshot.id == null) snapshot.withId()
                    if (rows.none { it === snapshot }) rows += snapshot
                    snapshot
                }
                "claim" ->
                    rows.find { it.id == args[0] && it.status == SnapshotStatus.QUEUED }?.let {
                        it.status = SnapshotStatus.COLLECTING
                        it.startedAt = args[1] as Instant
                        1
                    } ?: 0
                "ofTasksCompletedBefore" -> expired
                "delete" -> {
                    rows.remove(args[0])
                    null
                }
                else -> null
            }
        }
}

/** source_items as a list. */
internal class FakeItems {
    val rows = mutableListOf<SourceItem>()

    val repository: SourceItemRepository =
        Mockito.mock(SourceItemRepository::class.java) { call ->
            when (call.method.name) {
                "save", "saveAndFlush" -> (call.arguments[0] as SourceItem).also { if (it.id == null) it.withId() }.also { rows += it }
                "findBySnapshotIdOrderByCreatedAt" -> rows.filter { it.snapshotId == call.arguments[0] }
                "findBySnapshotIdAndSourceId" -> rows.find { it.snapshotId == call.arguments[0] && it.sourceId == call.arguments[1] }
                "countBySnapshotIdAndExecutionId" -> rows.count { it.snapshotId == call.arguments[0] && it.executionId == call.arguments[1] }.toLong()
                "countBySnapshotIdAndExecutionIdAndKind" ->
                    rows.count { it.snapshotId == call.arguments[0] && it.executionId == call.arguments[1] && it.kind == call.arguments[2] }.toLong()
                "delete" -> {
                    rows.remove(call.arguments[0])
                    null
                }
                else -> null
            }
        }
}

internal fun tasks(vararg all: DeliveryTask): DeliveryTaskRepository =
    Mockito.mock(DeliveryTaskRepository::class.java) { call ->
        when (call.method.name) {
            "findById" -> Optional.ofNullable(all.find { it.id == call.arguments[0] })
            "findByIssueKey" -> all.find { it.issueKey == call.arguments[0] }
            else -> null
        }
    }

/** Jira answering from maps; a key or a link in [failing] throws. */
internal class FakeJira(
    var issue: JsonNode?,
    var comments: List<JsonNode> = emptyList(),
    var webLinks: List<JsonNode> = emptyList(),
    var parents: Map<String, JsonNode> = emptyMap(),
    var files: Map<String, ByteArray> = emptyMap(),
    var updatedAt: Instant? = null,
    var failing: Set<String> = emptySet(),
) {
    val client: JiraClient =
        Mockito.mock(JiraClient::class.java) { call ->
            val args = call.arguments

            fun fail(what: String) {
                if (what in failing) throw IllegalStateException("$what refused (HTTP 500)")
            }
            when (call.method.name) {
                "browseBaseUrl" -> "https://x.atlassian.net/browse"
                "issueDocument" -> {
                    val key = args[0] as String
                    fail(key)
                    if (key == issue?.path("key")?.asText()) issue else parents[key] ?: throw IllegalStateException("no $key")
                }
                "allCommentDocuments" -> comments.also { fail("comments") }
                "remoteLinkDocuments" -> webLinks.also { fail("webLinks") }
                "issueUpdatedAt" -> updatedAt.also { fail("updated") }
                "streamAttachment" -> {
                    val url = args[0] as String
                    fail(url)
                    @Suppress("UNCHECKED_CAST")
                    (args[1] as (InputStream) -> Any?).invoke(ByteArrayInputStream(files.getValue(url)))
                }
                // An internal function: its JVM name carries the module's suffix.
                else -> if (call.method.name.startsWith("updatedOf")) call.callRealMethod() else null
            }
        }
}

/** GitHub answering the base commit of each repository; a repository in [failing] throws. */
internal fun gitHub(failing: Set<String> = emptySet()): GitHubClient =
    Mockito.mock(GitHubClient::class.java) { call ->
        when (call.method.name) {
            "getBranchSha" -> {
                val repo = call.arguments[1] as String
                if (repo in failing) throw IllegalStateException("GitHub refused $repo (HTTP 404)")
                "sha-of-$repo"
            }
            else -> null
        }
    }

/** Runs nothing by itself: the test runs [work] when it means to, and sees what was scheduled. */
internal class HeldRunner : SourceCollectorRunner {
    val work = mutableListOf<Runnable>()
    val schedules = mutableListOf<Duration>()

    /** What [every] registered, in order — so a test can run a scheduled pass itself, as the real scheduler eventually would. */
    val scheduled = mutableListOf<Runnable>()

    override fun submit(work: Runnable) {
        this.work += work
    }

    override fun every(
        period: Duration,
        work: Runnable,
    ) {
        schedules += period
        scheduled += work
    }

    fun runAll() {
        while (work.isNotEmpty()) work.removeAt(0).run()
    }
}

/** A transaction manager whose transactions do nothing — what the collector's own transactions run on in a test. */
internal fun noTransactions(): PlatformTransactionManager =
    Mockito.mock(PlatformTransactionManager::class.java) { call ->
        if (call.method.name == "getTransaction") {
            SimpleTransactionStatus()
        } else {
            null
        }
    }

/** phase_executions as a list. */
internal fun executions(vararg all: PhaseExecution): PhaseExecutionRepository =
    Mockito.mock(PhaseExecutionRepository::class.java) { call ->
        if (call.method.name == "findById") Optional.ofNullable(all.find { it.id == call.arguments[0] }) else null
    }

/** A run of [task]'s [phase], attempt [attempt], in [state], claimed by [agent]. */
internal fun execution(
    task: DeliveryTask,
    state: ExecutionState = ExecutionState.CLAIMED,
    agent: String? = "mac-1",
    phase: String = "RESEARCH",
    attempt: Int = 1,
    repo: String? = null,
): PhaseExecution =
    PhaseExecution(
        taskId = task.id,
        kind = ExecutionKind.PHASE,
        issueKey = task.issueKey,
        repo = repo,
        phaseKey = phase,
        attempt = attempt,
        state = state,
    ).withId()
        .also { it.claimedBy = agent }

/** The agent registry: each named agent serving [phases]. */
internal fun agents(vararg agents: Pair<String, String>): DeliveryAgentRepository =
    Mockito.mock(DeliveryAgentRepository::class.java) { call ->
        if (call.method.name != "findByName") return@mock null
        agents.firstOrNull { it.first == call.arguments[0] }?.let { (name, phases) ->
            DeliveryAgent(name = name, ownerEmail = "owner@acme.example", phases = phases)
        }
    }

/** Confluence answering from maps: pages by id, attachments by page, bytes by download link; a page in [failing] throws. */
internal class FakeConfluence(
    var pages: Map<String, JsonNode> = emptyMap(),
    var attachments: Map<String, List<JsonNode>> = emptyMap(),
    var files: Map<String, ByteArray> = emptyMap(),
    var failing: Set<String> = emptySet(),
    /** `type:id` → what it sits under, its parent's id and type; one not here is at the top of its space, one in [lost] throws. */
    var parents: Map<String, Pair<String, String>> = emptyMap(),
    var lost: Set<String> = emptySet(),
    /** Space id → key; one not here cannot be read. */
    var spaces: Map<String, String> = emptyMap(),
) {
    val client: ConfluenceClient =
        Mockito.mock(ConfluenceClient::class.java) { call ->
            val args = call.arguments
            when (call.method.name) {
                "page" -> {
                    val id = args[0] as String
                    if (id in failing) throw IllegalStateException("[Confluence] HTTP 404: no page $id")
                    pages[id] ?: throw IllegalStateException("[Confluence] HTTP 404: no page $id")
                }
                "attachments" -> attachments[args[0] as String].orEmpty()
                "download" -> {
                    val bytes = files[args[0] as String] ?: throw IllegalStateException("[Confluence] the download answered 404")
                    @Suppress("UNCHECKED_CAST")
                    (args[1] as (InputStream) -> Any?).invoke(ByteArrayInputStream(bytes))
                }
                "pageUrl" -> "https://acme.atlassian.net/wiki" + (args[0] as JsonNode).path("_links").path("webui").asText()
                "spaceKeyOf" -> spaces[args[0] as String] ?: throw IllegalStateException("[Confluence] HTTP 404: no space ${args[0]}")
                "parentOf" -> {
                    val key = "${args[0]}:${args[1]}"
                    if (key in lost) throw IllegalStateException("[Confluence] HTTP 403: not permitted")
                    parents[key]
                }
                else -> null
            }
        }
}

/** The data API answering from a map — `METHOD /path?query` → JSON — and keeping every call it was sent; anything else is a 404. */
internal class FakeDataApi(
    var answers: Map<String, String> = emptyMap(),
) {
    val calls = mutableListOf<String>()
    val bodies = mutableListOf<JsonNode?>()

    val client: DataApiClient =
        Mockito.mock(DataApiClient::class.java) { call ->
            if (call.method.name != "call") return@mock null
            val (method, path) = call.arguments[0] as String to call.arguments[1] as String

            @Suppress("UNCHECKED_CAST")
            val query = call.arguments[2] as Map<String, String>
            val asked = "$method $path" + if (query.isEmpty()) "" else "?" + query.entries.joinToString("&") { "${it.key}=${it.value}" }
            calls += asked
            bodies += call.arguments[3] as JsonNode?
            val answer = answers[asked] ?: throw IllegalStateException("[Data API] HTTP 404 for $asked")
            JsonMarkdown.MAPPER
                .readTree(answer)
        }
}

/** The example organization's sections with [keys]' turned on. */
internal fun sectionsWithOn(vararg keys: String): Map<String, String> =
    ExampleSources.values +
        keys.associateWith {
            ExampleSources.values
                .getValue(it)
                .replace("\"enabled\":false", "\"enabled\":true")
        }

/** The source kinds over these clients: the collector's own, and those of the connectors [sources] turns on. */
internal fun kinds(
    sources: SourceSettings,
    jira: JiraClient,
    folder: SnapshotFolder,
    figma: FigmaClient =
        Mockito.mock(FigmaClient::class.java),
    confluence: ConfluenceClient = FakeConfluence().client,
    dataApi: DataApiClient = FakeDataApi().client,
    logs: CloudWatchLogsReader =
        Mockito.mock(CloudWatchLogsReader::class.java),
): SourceKinds =
    SourceKinds(
        sources,
        jira,
        LinkedSourceLoader(jira, figma, folder, sources),
        ConfluencePages(confluence, folder),
        DataApiRecipes(dataApi, folder),
        LogSources(dataApi, logs, folder, sources),
    )
