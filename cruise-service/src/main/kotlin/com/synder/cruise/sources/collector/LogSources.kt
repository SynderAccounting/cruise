package com.synder.cruise.sources.collector

import com.fasterxml.jackson.databind.JsonNode
import com.synder.cruise.integration.cloudwatch.CloudWatchLogsReader
import com.synder.cruise.integration.dataapi.DataApiClient
import com.synder.cruise.sources.CloudWatchSourceConfig
import com.synder.cruise.sources.SourceSettings
import com.synder.cruise.sources.collector.domain.SourceItemKind
import com.synder.cruise.sources.render.JsonLimits
import com.synder.cruise.sources.render.JsonMarkdown
import com.synder.cruise.sources.render.LogMarkdown
import java.nio.file.Path
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import org.springframework.stereotype.Component
import org.springframework.web.util.UriUtils

/**
 * The log lines of one id → `sources/logs/<source>-<id>.md` — the analyst agent's `load_sync_logs`, with what it knew
 * moved to `sources.cloudwatch`: the window comes from the data API's call the log source names, never from whoever asks,
 * and the query is the source's own with the id filled in. Only an id that is plain letters, digits and `._:-` goes into
 * a query. What cannot be read is recorded on its item, with the reason.
 */
@Component
class LogSources(
    private val dataApi: DataApiClient,
    private val reader: CloudWatchLogsReader,
    private val folder: SnapshotFolder,
    private val sources: SourceSettings,
) {
    fun load(
        link: TicketLink,
        reason: String,
        dir: Path,
        recorder: SnapshotRecorder,
        config: CloudWatchSourceConfig,
    ) {
        fun notLoaded(problem: String) {
            recorder.notLoaded(link.sourceId, SourceItemKind.LOGS, link.ref, link.ref, reason, problem)
        }
        val (name, id) = idsOf(link.sourceId)
        val source = config.logs[name]
        if (source == null || !source.idRegex.matches(id) || !SAFE_ID.matches(id)) return notLoaded("no log source $name reads $id")
        if (runCatching { sources.dataApi() }.getOrNull() ==
            null
        ) {
            return notLoaded("the window is read from the data API, which is off on this portal")
        }
        val window = source.window
        val answer =
            try {
                dataApi.call("GET", window.api.replace("{id}", UriUtils.encodePathSegment(id, Charsets.UTF_8)))
            } catch (e: Exception) {
                return notLoaded("the window could not be read from the data API: ${e.message}")
            }
        val start = instant(at(answer, window.start)) ?: return notLoaded("the data API gave no ${window.start}: there is no window to query")
        val ended = instant(at(answer, window.end))
        val end = ended?.plusSeconds(window.padSeconds.toLong()) ?: start.plus(Duration.ofMinutes(window.openMinutes.toLong()))
        val query = source.query.replace("{id}", id).replace("{limit}", config.limits.lines.toString())
        val found =
            try {
                reader.lines(config, source.logGroup, query, start, end)
            } catch (e: Exception) {
                return notLoaded("CloudWatch: ${e.message}")
            }
        val title = source.title.replace("{id}", id)
        val span = Duration.between(start, end)
        val rows =
            listOf(
                "Window" to "${UTC.format(start)} → ${UTC.format(end)} (${span.toMinutes()} min ${span.toSecondsPart()} s" +
                    (if (ended == null) "; no ${window.end}: its first ${window.openMinutes} min" else "") + ")",
                "Log group" to "`${source.logGroup}` (${config.region})",
                "Query" to "`${query.lines().joinToString(" ") { it.trim() }}`",
                "Lines" to "${found.lines.size} of ${found.matched} matched; ${found.scannedRecords} records, ${found.scannedBytes} bytes scanned",
            )
        val loaded = "Loaded from CloudWatch Logs by the collector on ${MINUTE.format(Instant.now())}: $reason"
        val markdown = LogMarkdown.render(title, loaded, rows, found.lines, config.limits.fileChars, JsonMarkdown(YAML))
        val path = folder.writeText(dir, "sources/logs/${SnapshotFolder.safeName("$name-$id.md", "$name.md")}", markdown)
        recorder.loaded(link.sourceId, SourceItemKind.LOGS, title, link.ref, path, reason)
    }

    /** The value at a dotted [path] of [answer], or null. */
    private fun at(
        answer: JsonNode,
        path: String,
    ): JsonNode? = path.split('.').fold<String, JsonNode?>(answer) { node, part -> node?.get(part) }?.takeIf { JsonMarkdown.present(it) }

    companion object {
        /** A log source's id: `logs:<source>:<id>`. */
        const val PREFIX = "logs:"

        /** What may go into a query: nothing that could end the string it is written in. */
        val SAFE_ID = Regex("[A-Za-z0-9._:-]{1,100}")

        /** How a log line's JSON is laid out: in full, as a line's own length already caps it. */
        private val YAML = JsonLimits(stringChars = 100_000, listItems = 10_000, labelKeys = emptyList())
        private val UTC: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss 'UTC'").withZone(ZoneOffset.UTC)
        private val MINUTE: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm 'UTC'").withZone(ZoneOffset.UTC)

        fun idsOf(sourceId: String): Pair<String, String> {
            val rest = sourceId.removePrefix(PREFIX)
            return rest.substringBefore(':') to rest.substringAfter(':')
        }

        /** A moment from an ISO timestamp or epoch milliseconds, to the second; null for anything else. */
        fun instant(value: JsonNode?): Instant? {
            if (value == null) return null
            if (value.isIntegralNumber) return Instant.ofEpochMilli(value.asLong()).truncatedTo(ChronoUnit.SECONDS)
            if (!value.isTextual) return null
            val text = value.asText().trim()
            val parsed =
                runCatching { OffsetDateTime.parse(text).toInstant() }.getOrNull()
                    ?: runCatching { LocalDateTime.parse(text).toInstant(ZoneOffset.UTC) }.getOrNull()
                    ?: text.toLongOrNull()?.let(Instant::ofEpochMilli)
            return parsed?.truncatedTo(ChronoUnit.SECONDS)
        }
    }
}
