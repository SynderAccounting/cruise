package com.synder.cruise.sources.collector

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ObjectNode
import com.synder.cruise.configuration.PortalLinks
import com.synder.cruise.configuration.ProjectAddress
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.integration.cloudwatch.CloudWatchLogsReader
import com.synder.cruise.integration.cloudwatch.LogLines
import com.synder.cruise.integration.figma.FigmaClient
import com.synder.cruise.integration.figma.FigmaNode
import com.synder.cruise.integration.figma.FigmaNodes
import com.synder.cruise.settings.domain.PlatformSettingKeys
import com.synder.cruise.sources.ExampleSources
import com.synder.cruise.sources.SourceSettingKeys
import com.synder.cruise.sources.collector.domain.SnapshotStatus
import com.synder.cruise.sources.collector.domain.SnapshotTrigger
import com.synder.cruise.sources.collector.domain.SourceItemStatus
import com.synder.cruise.sources.collector.domain.SourceSnapshot
import com.synder.cruise.sources.sourceSettingsOf
import java.nio.file.Path
import java.time.Instant
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.mockito.Mockito

/** One collection, end to end on a temporary volume: what lands in the folder and in the rows, and what makes it PARTIAL. */
class SnapshotCollectionTest {
    @TempDir lateinit var base: Path

    private val mapper = ObjectMapper()
    private val items = FakeItems()
    private val task = task(repos = listOf("core", "accounting-ui"))
    private val snapshot =
        SourceSnapshot(
            taskId = task.id!!,
            number = 1,
            trigger = SnapshotTrigger.REFRESH,
            requestedBy = "kate@acme.example",
        ).withId()

    private fun json(text: String): JsonNode = mapper.readTree(text)

    private fun attachment(
        id: String,
        name: String,
        size: Long,
    ) = """{"id": "$id", "filename": "$name", "mimeType": "image/png", "size": $size, "content": "https://x.atlassian.net/att/$id"}"""

    private val issue =
        json(
            """{"key": "ACME-1", "names": {}, "fields": {
                 "summary": "Export invoices", "updated": "2026-10-14T17:03:10.123+0000",
                 "parent": {"key": "ACME-0"},
                 "description": {"type": "doc", "content": [{"type": "paragraph", "content": [{"type": "text", "text": "As a user"}]}]},
                 "comment": {"comments": [{"author": {"displayName": "Embedded"}, "created": "2026-10-01T00:00:00.000+0000",
                    "body": {"type": "doc", "content": [{"type": "paragraph", "content": [{"type": "text", "text": "first page"}]}]}}]},
                 "attachment": [${attachment(
                "10",
                "a.png",
                3,
            )}, ${attachment("11", "a.png", 2)}, ${attachment("12", "huge.zip", 60L * 1024 * 1024)}]}}""",
        )

    private val jira =
        FakeJira(
            issue = issue,
            comments = listOf(json("""{"author": {"displayName": "Ann"}, "created": "2026-10-02T10:00:00.000+0000", "body": "Plain"}""")),
            webLinks = listOf(json("""{"object": {"url": "https://example.com/spec", "title": "Spec"}}""")),
            parents = mapOf("ACME-0" to json("""{"key": "ACME-0", "fields": {"summary": "Epic", "issuetype": {"name": "Epic"}}}""")),
            files = mapOf("https://x.atlassian.net/att/10" to ByteArray(3), "https://x.atlassian.net/att/11" to ByteArray(2)),
        )

    private fun collection(
        collector: String = ExampleSources.values.getValue(SourceSettingKeys.COLLECTOR),
        settings: Map<String, String> = emptyMap(),
        failingRepos: Set<String> = emptySet(),
        sections: Map<String, String> = ExampleSources.values,
        dataApi: FakeDataApi = FakeDataApi(),
        logs: CloudWatchLogsReader =
            Mockito.mock(CloudWatchLogsReader::class.java),
    ): SnapshotCollection {
        val delivery =
            deliverySettings(
                mapOf(
                    DeliverySettingKeys.REPOS_BASE_PATH to base.toString(),
                    DeliverySettingKeys.GITHUB_ORG to "acme-org",
                    DeliverySettingKeys.BASE_BRANCH to "production",
                ) + settings,
            )
        val sources = sourceSettingsOf(sections + (SourceSettingKeys.COLLECTOR to collector))
        val folder = SnapshotFolder(delivery)
        return SnapshotCollection(
            jira = jira.client,
            gitHub = gitHub(failingRepos),
            folder = folder,
            sources = sources,
            settings = delivery,
            items = items.repository,
            kinds = kinds(sources, jira.client, folder, figma, dataApi = dataApi.client, logs = logs),
            portalLinks = PortalLinks("https://cruise.example.com") { ProjectAddress("acme", "web") },
        )
    }

    /** Figma with one frame, 1:23, of file AbCdEfGhIj12. */
    private val figma: FigmaClient =
        Mockito.mock(FigmaClient::class.java) { call ->
            when (call.method.name) {
                "nodes" ->
                    FigmaNodes(
                        "App",
                        "v42",
                        listOf(FigmaNode("1:23", json("""{"id": "1:23", "name": "Checkout", "type": "FRAME", "children": []}"""))),
                    )
                "renderPngUrls" -> mapOf("1:23" to "https://figma-alpha.s3/1-23.png")
                "download" -> byteArrayOf(1, 2, 3)
                else -> null
            }
        }

    private val dir: Path get() = base.resolve(".sources/ACME-1/snap-1")

    private fun item(sourceId: String) = items.rows.single { it.sourceId == sourceId }

    @Test
    fun `the ticket, its files and the base commit of each repository land in the snapshot`() {
        jira.issue =
            (issue.deepCopy<JsonNode>() as ObjectNode).also { copy ->
                (copy["fields"] as ObjectNode)
                    .putArray("attachment")
                    .add(json(attachment("10", "a.png", 3)))
                    .add(json(attachment("11", "a.png", 2)))
            }

        val outcome = collection().run(snapshot, task)

        assertThat(outcome).isEqualTo(CollectionOutcome(SnapshotStatus.READY, null, Instant.parse("2026-10-14T17:03:10.123Z")))
        assertThat(dir.resolve("ticket.md"))
            .content()
            .contains("# ACME-1 — Export invoices")
            .contains("### 1. Ann, 2026-10-02 10:00 — newest")
            .contains("## Parent: ACME-0 — Epic")
            .contains("- [Spec](https://example.com/spec)")
            .contains("| Cruise | [ACME-1](https://cruise.example.com/o/acme/p/web/delivery/ACME-1) |")
        assertThat(dir.resolve("attachments/a.png")).hasSize(3)
        assertThat(dir.resolve("attachments/11-a.png")).hasSize(2)
        assertThat(dir.resolve("sources/index.md")).content().contains("| Jira issue: ACME-1 — Export invoices | [../ticket.md]")
        assertThat(item("jira:ACME-1").path).isEqualTo("ticket.md")
        assertThat(item("jira-attachment:11").path).isEqualTo("attachments/11-a.png")
        assertThat(item("jira-attachment:11").sizeBytes).isEqualTo(2)
        assertThat(item("repository:core").revision).isEqualTo("sha-of-core")
        assertThat(item("repository:accounting-ui").ref).isEqualTo("acme-org/accounting-ui")
        assertThat(items.rows).allMatch { it.status == SourceItemStatus.LOADED && it.loadedBy == "collector" }
    }

    @Test
    fun `what the ticket links to comes along, up to the limit of each kind`() {
        jira.issue =
            json(
                """{"key": "ACME-1", "names": {}, "fields": {"summary": "Export invoices", "attachment": [],
                   "description": {"type": "doc", "content": [{"type": "paragraph", "content": [{"type": "text",
                     "text": "See https://x.atlassian.net/browse/ACME-2 and https://x.atlassian.net/browse/ACME-3, the design https://www.figma.com/design/AbCdEfGhIj12/App?node-id=1-23"}]}]}}}""",
            )
        jira.parents += "ACME-2" to json("""{"key": "ACME-2", "fields": {"summary": "API"}}""")
        val collector = ExampleSources.values.getValue(SourceSettingKeys.COLLECTOR).replace("\"linkedIssues\":20", "\"linkedIssues\":1")

        val outcome = collection(collector = collector).run(snapshot, task)

        assertThat(item("jira:ACME-2").path).isEqualTo("sources/jira/ACME-2.md")
        assertThat(item("jira:ACME-2").reason).isEqualTo("linked from the ticket (Description)")
        assertThat(item("jira:ACME-3").problem).isEqualTo("not tried: the collector loads the first 1 such links")
        assertThat(item("figma:AbCdEfGhIj12:1:23").path).isEqualTo("sources/figma/AbCdEfGhIj12-1-23.md")
        assertThat(dir.resolve("sources/figma/AbCdEfGhIj12-1-23.md")).content().contains("## Frame: Checkout (1:23)")
        assertThat(dir.resolve("sources/index.md"))
            .content()
            .contains("| Jira issue: ACME-2 — API | [jira/ACME-2.md](<jira/ACME-2.md>) |")
            .contains("| Jira issue | ACME-3 | collector")
        assertThat(outcome.status).isEqualTo(SnapshotStatus.PARTIAL)
    }

    @Test
    fun `a job the ticket links to brings its lines when its log source preloads with jobs`() {
        jira.issue =
            json(
                """{"key": "ACME-1", "names": {}, "fields": {"summary": "Export invoices", "attachment": [],
                   "description": {"type": "doc", "content": [{"type": "paragraph", "content": [{"type": "text",
                     "text": "It failed: https://app.example.com/job/show/700100200 and https://app.example.com/job/show/700100201"}]}]}}}""",
            )
        val job = """{"id": 700100200, "status": "FAILED", "job": {"start": "2026-10-16T08:00:00Z", "end": "2026-10-16T08:01:00Z"}}"""
        val dataApi = FakeDataApi(mapOf("GET /jobs/700100200" to job, "GET /jobs/700100201" to job.replace("700100200", "700100201")))
        val on = sectionsWithOn(SourceSettingKeys.DATA_API, SourceSettingKeys.CLOUDWATCH)
        val preloading =
            on.getValue(SourceSettingKeys.CLOUDWATCH).replace(
                "\"openMinutes\":15}},\"job-rollback-logs\"",
                "\"openMinutes\":15},\"preload\":{\"with\":\"job\",\"max\":1}},\"job-rollback-logs\"",
            )
        val asked = mutableListOf<String>()
        val logs =
            Mockito.mock(CloudWatchLogsReader::class.java) { call ->
                if (call.method.name != "lines") return@mock null
                asked += call.arguments[2] as String
                LogLines(listOf("2026-10-16 08:00:01.000" to "started"), 1, 10, 100)
            }

        collection(sections = on + (SourceSettingKeys.CLOUDWATCH to preloading), dataApi = dataApi, logs = logs).run(snapshot, task)

        assertThat(item("data-api:job:700100200").status).isEqualTo(SourceItemStatus.LOADED)
        assertThat(item("logs:job-logs:700100200").reason).isEqualTo("the lines of a source the ticket links to (Description)")
        assertThat(item("logs:job-logs:700100200").path).isEqualTo("sources/logs/job-logs-700100200.md")
        assertThat(item("logs:job-logs:700100201").problem).isEqualTo("not tried: the collector loads the first 1 such links")
        assertThat(asked.single()).contains("'700100200'")
        assertThat(items.rows.map { it.sourceId }).noneMatch { it.startsWith("logs:job-rollback-logs") }
    }

    /** Its section was switched on before the platform restricted the data API: the collector still takes nothing of it. */
    @Test
    fun `the collector skips the data API in an organization it is not available to, whatever its section says`() {
        jira.issue =
            json(
                """{"key": "ACME-1", "names": {}, "fields": {"summary": "Export invoices", "attachment": [],
                   "description": {"type": "doc", "content": [{"type": "paragraph", "content": [{"type": "text",
                     "text": "It failed: https://app.example.com/job/show/700100200"}]}]}}}""",
            )
        val dataApi = FakeDataApi(mapOf("GET /jobs/700100200" to """{"id": 700100200, "status": "FAILED"}"""))
        val on = sectionsWithOn(SourceSettingKeys.DATA_API) + (PlatformSettingKeys.RESTRICTED_INTEGRATIONS to """["DATA_API"]""")

        val outcome = collection(sections = on, dataApi = dataApi).run(snapshot, task)

        assertThat(outcome.status).isEqualTo(SnapshotStatus.READY)
        assertThat(items.rows.map { it.sourceId }).noneMatch { it.startsWith("data-api:") }
        assertThat(dataApi.calls).isEmpty()
    }

    @Test
    fun `a Figma link cut short in a paste fails nothing`() {
        jira.issue =
            json(
                """{"key": "ACME-1", "names": {}, "fields": {"summary": "Export invoices", "attachment": [],
                   "description": {"type": "doc", "content": [{"type": "paragraph", "content": [{"type": "text",
                     "text": "the design https://www.figma.com/design/AbCdEfGhIj12/App?node-id=1%"}]}]}}}""",
            )

        val outcome = collection().run(snapshot, task)

        assertThat(outcome.status).isNotEqualTo(SnapshotStatus.FAILED)
        assertThat(items.rows.map { it.sourceId }).contains("figma:AbCdEfGhIj12:1%")
    }

    @Test
    fun `an issue Jira will not give is a failed snapshot with nothing in it`() {
        jira.failing = setOf("ACME-1")

        val outcome = collection().run(snapshot, task)

        assertThat(outcome.status).isEqualTo(SnapshotStatus.FAILED)
        assertThat(outcome.error).startsWith("Jira could not be read: ACME-1 refused")
        assertThat(dir.resolve("ticket.md")).doesNotExist()
        assertThat(items.rows).isEmpty()
    }

    @Test
    fun `an attachment over the size limit is named, not taken, and the snapshot is partial`() {
        val outcome = collection().run(snapshot, task)

        assertThat(outcome.status).isEqualTo(SnapshotStatus.PARTIAL)
        assertThat(item("jira-attachment:12").status).isEqualTo(SourceItemStatus.NOT_LOADED)
        assertThat(item("jira-attachment:12").problem).isEqualTo("skipped: over 50 MB")
        assertThat(dir.resolve("ticket.md"))
            .content()
            .contains("## What could not be loaded\n\n- Attachment huge.zip: skipped: over 50 MB")
            .contains("| huge.zip — skipped: over 50 MB |")
        assertThat(dir.resolve("attachments/huge.zip")).doesNotExist()
    }

    @Test
    fun `past the count limit an attachment is not taken`() {
        val collector = ExampleSources.values.getValue(SourceSettingKeys.COLLECTOR).replace("\"maxCount\":100", "\"maxCount\":1")

        collection(collector = collector).run(snapshot, task)

        assertThat(item("jira-attachment:10").status).isEqualTo(SourceItemStatus.LOADED)
        assertThat(item("jira-attachment:11").problem).isEqualTo("not taken: the collector takes the first 1 attachments")
    }

    @Test
    fun `a file larger than Jira said is cut off at the limit and left out`() {
        jira.files += "https://x.atlassian.net/att/10" to ByteArray(200)
        val collector = ExampleSources.values.getValue(SourceSettingKeys.COLLECTOR).replace("\"maxBytes\":52428800", "\"maxBytes\":100")

        collection(collector = collector).run(snapshot, task)

        assertThat(item("jira-attachment:10").problem).isEqualTo("skipped: over 100 bytes")
        assertThat(dir.resolve("attachments/a.png")).doesNotExist()
    }

    @Test
    fun `comments Jira will not page are the first page, and the gap is named`() {
        jira.failing = setOf("comments", "webLinks")

        val outcome = collection().run(snapshot, task)

        assertThat(outcome.status).isEqualTo(SnapshotStatus.PARTIAL)
        assertThat(dir.resolve("ticket.md"))
            .content()
            .contains("- Comments: could not be read (comments refused (HTTP 500))")
            .contains("- Web links: could not be read (webLinks refused (HTTP 500))")
            .contains("### 1. Embedded, 2026-10-01 00:00 — newest")
    }

    @Test
    fun `a repository whose commit cannot be read is named with the reason`() {
        val outcome = collection(failingRepos = setOf("accounting-ui")).run(snapshot, task)

        assertThat(outcome.status).isEqualTo(SnapshotStatus.PARTIAL)
        assertThat(
            item("repository:accounting-ui").problem,
        ).isEqualTo("the production commit could not be read: GitHub refused accounting-ui (HTTP 404)")
        assertThat(item("repository:core").status).isEqualTo(SourceItemStatus.LOADED)
    }

    @Test
    fun `without an organisation no commit is guessed`() {
        collection(settings = mapOf(DeliverySettingKeys.GITHUB_ORG to " ")).run(snapshot, task)

        assertThat(item("repository:core").problem).isEqualTo("delivery.github-org is not set")
    }
}
