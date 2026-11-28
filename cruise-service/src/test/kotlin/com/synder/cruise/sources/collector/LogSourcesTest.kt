package com.synder.cruise.sources.collector

import com.synder.cruise.integration.cloudwatch.CloudWatchLogsReader
import com.synder.cruise.integration.cloudwatch.LogLines
import com.synder.cruise.sources.SourceSettingKeys
import com.synder.cruise.sources.SourceSettings
import com.synder.cruise.sources.collector.domain.SourceItemKind
import com.synder.cruise.sources.render.JsonLimits
import com.synder.cruise.sources.render.JsonMarkdown
import com.synder.cruise.sources.render.LogMarkdown
import com.synder.cruise.sources.sourceSettingsOf
import java.nio.file.Path
import java.time.Instant
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.mockito.Mockito

/** A job's log lines into the snapshot — the window from the data API, the query the section's — as the analyst agent loaded them. */
class LogSourcesTest {
    @TempDir lateinit var base: Path

    private val items = FakeItems()
    private val sources = sourceSettingsOf(sectionsWithOn(SourceSettingKeys.DATA_API, SourceSettingKeys.CLOUDWATCH))
    private val config = sources.cloudwatch()!!
    private val dataApi =
        FakeDataApi(
            mapOf(
                "GET /jobs/700100200" to """{"job":{"start":"2026-08-16T20:30:20.123Z","end":1786912245000}}""",
                "GET /jobs/5" to """{"job":{"start":"2026-08-16T20:30:20Z"}}""",
                "GET /jobs/6" to """{"job":{}}""",
            ),
        )

    /** What the reader was asked: the query and the window. */
    private val asked = mutableListOf<Triple<String, Instant, Instant>>()

    private val reader: CloudWatchLogsReader =
        Mockito.mock(CloudWatchLogsReader::class.java) { call ->
            if (call.method.name != "lines") return@mock null
            asked += Triple(call.arguments[2] as String, call.arguments[3] as Instant, call.arguments[4] as Instant)
            LogLines(listOf("2026-08-16 20:30:21.000" to """Request body: {"id": 7, "lines": [{"sku": "A"}], "note": ""} sent"""), 1, 40, 4096)
        }

    private val folder by lazy { SnapshotFolder(deliverySettings(base)) }
    private val dir by lazy { folder.fresh("ACME-1", 1) }

    private fun load(
        id: String,
        on: SourceSettings = sources,
    ) = LogSources(dataApi.client, reader, folder, on).load(
        TicketLink("job-logs", id, "logs:job-logs:$id", "a request"),
        "compare with the failed job",
        dir,
        SnapshotRecorder(UUID.randomUUID(), items.repository, "RESEARCH #1", UUID.randomUUID()),
        config,
    )

    @Test
    fun `the lines of a job are queried over the window the data API gives, padded after its end`() {
        load("700100200")

        val (query, start, end) = asked.single()
        assertThat(query).contains("filter strcontains(@message, '700100200')").contains("limit 1000")
        assertThat(start).isEqualTo(Instant.parse("2026-08-16T20:30:20Z"))
        assertThat(end).isEqualTo(Instant.parse("2026-08-16T20:30:46Z"))
        assertThat(base.resolve(".sources/ACME-1/snap-1/sources/logs/job-logs-700100200.md"))
            .content()
            .contains("# Logs of job 700100200")
            .contains("| Log group | `app-worker` (us-west-2) |")
            .contains("2026-08-16 20:30:21.000  Request body:")
            .contains("    id: 7\n    lines:\n      - sku: A\n    sent")
        assertThat(items.rows.single().kind).isEqualTo(SourceItemKind.LOGS)
    }

    @Test
    fun `a job without an end is queried over its first minutes, and one without a start not at all`() {
        load("5")
        load("6")

        val (_, start, end) = asked.single()
        assertThat(end).isEqualTo(start.plusSeconds(15 * 60))
        assertThat(items.rows.last().problem).isEqualTo("the data API gave no job.start: there is no window to query")
    }

    @Test
    fun `without the data API there is no window, and nothing is queried`() {
        load("700100200", on = sourceSettingsOf(sectionsWithOn(SourceSettingKeys.CLOUDWATCH)))

        assertThat(items.rows.single().problem).isEqualTo("the window is read from the data API, which is off on this portal")
        assertThat(asked).isEmpty()
    }

    @Test
    fun `an id that could end the query's string never reaches it`() {
        load("1') | fields @message")

        assertThat(items.rows.single().problem).startsWith("no log source job-logs reads")
        assertThat(dataApi.calls).isEmpty()
    }

    @Test
    fun `a line's JSON is unpacked under it, and a long line wraps`() {
        val json = JsonMarkdown(JsonLimits(100_000, 10_000, emptyList()))

        assertThat(LogMarkdown.entry("t", "plain " + "x".repeat(LogMarkdown.WRAP), json)).hasSize(2)
        assertThat(LogMarkdown.entry("2026-10-16 10:00:00.000", """{"level":"info","msg":"started"}""", json))
            .containsExactly("2026-10-16 10:00:00.000", "    level: info", "    msg: started")
        assertThat(LogMarkdown.pieces("""payload: {"a": 1} and {"not": "after a word"}""").map { it.toString() })
            .containsExactly("payload: ", """{"a":1}""", """ and {"not": "after a word"}""")
    }
}
