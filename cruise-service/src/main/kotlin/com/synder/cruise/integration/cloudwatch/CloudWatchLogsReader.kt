package com.synder.cruise.integration.cloudwatch

import com.synder.cruise.integration.IntegrationException
import com.synder.cruise.sources.CloudWatchSourceConfig
import com.synder.cruise.sources.SourceSettings
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import mu.KotlinLogging
import org.springframework.stereotype.Component
import software.amazon.awssdk.core.exception.SdkException
import software.amazon.awssdk.services.cloudwatchlogs.CloudWatchLogsClient
import software.amazon.awssdk.services.cloudwatchlogs.model.GetQueryResultsRequest
import software.amazon.awssdk.services.cloudwatchlogs.model.GetQueryResultsResponse
import software.amazon.awssdk.services.cloudwatchlogs.model.QueryStatus
import software.amazon.awssdk.services.cloudwatchlogs.model.StartQueryRequest
import software.amazon.awssdk.services.cloudwatchlogs.model.StopQueryRequest

private val logger = KotlinLogging.logger {}

/**
 * Reads log lines through CloudWatch Logs Insights — start a query, poll it, stop it — under the limits of
 * `sources.cloudwatch`, whoever asks: a window longer than it allows is not queried; one query runs at a time; a query
 * still running past the timeout is stopped; every line passes the section's masks, then is cut to its length. Nothing
 * here writes to AWS but the query itself.
 */
@Component
class CloudWatchLogsReader(
    private val clients: CloudWatchClients,
    private val sources: SourceSettings,
) {
    private val running = ReentrantLock()

    /** How a poll waits, and what time it is — a test's clock moves only when it waits. */
    internal var sleep: (Long) -> Unit = Thread::sleep
    internal var nanoTime: () -> Long = System::nanoTime

    /** The lines [query] finds in [logGroup] from [start] to [end], oldest first. */
    fun lines(
        config: CloudWatchSourceConfig,
        logGroup: String,
        query: String,
        start: Instant,
        end: Instant,
    ): LogLines {
        if (!end.isAfter(start)) throw IntegrationException("CloudWatch", "the window is empty")
        val window = Duration.between(start, end)
        val longest = Duration.ofMinutes(config.limits.windowMinutes.toLong())
        if (window > longest) throw WindowTooLong("the window is ${minutes(window)}, over the ${minutes(longest)} a query may scan")
        val answer = running.withLock { run(config, logGroup, query, start, end) }
        val lines =
            answer.results().map { row ->
                val fields = row.associate { it.field() to it.value() }
                fields["@timestamp"].orEmpty() to mask(config, fields["@message"].orEmpty()).take(config.limits.lineChars)
            }
        val statistics = answer.statistics()
        return LogLines(
            lines = lines.reversed(), // the query keeps the newest lines; they read oldest first
            matched = statistics?.recordsMatched()?.toLong() ?: 0,
            scannedRecords = statistics?.recordsScanned()?.toLong() ?: 0,
            scannedBytes = statistics?.bytesScanned()?.toLong() ?: 0,
        )
    }

    /** Proves the keys may query every log group of the section: one second of each, ten minutes ago. Throws, saying why. */
    fun check() {
        val section = sources.cloudwatchSection() ?: throw IntegrationException("CloudWatch", "sources.cloudwatch is blank")
        val moment = Instant.now().minus(CHECK_AGO).truncatedTo(ChronoUnit.SECONDS)
        section.logs.values.map { it.logGroup }.distinct().forEach { group ->
            lines(section, group, "fields @timestamp | limit 1", moment, moment.plusSeconds(1))
        }
    }

    /** [line] with every mask of the section applied, in order. */
    fun mask(
        config: CloudWatchSourceConfig,
        line: String,
    ): String = config.masks.fold(line) { text, mask -> mask.regex.replace(text, mask.replace) }

    private fun run(
        config: CloudWatchSourceConfig,
        logGroup: String,
        query: String,
        start: Instant,
        end: Instant,
    ): GetQueryResultsResponse {
        val client = clients.client(config.region)
        var queryId: String? = null
        try {
            queryId =
                client
                    .startQuery(
                        StartQueryRequest
                            .builder()
                            .logGroupName(logGroup)
                            .startTime(start.epochSecond)
                            .endTime(end.epochSecond)
                            .queryString(query)
                            .limit(config.limits.lines)
                            .build(),
                    ).queryId()
            val deadline = nanoTime() + Duration.ofSeconds(config.limits.timeoutSeconds.toLong()).toNanos()
            var wait = FIRST_WAIT
            while (true) {
                sleep(wait)
                val answer = client.getQueryResults(GetQueryResultsRequest.builder().queryId(queryId).build())
                when (answer.status()) {
                    QueryStatus.COMPLETE -> return answer
                    QueryStatus.FAILED, QueryStatus.CANCELLED, QueryStatus.TIMEOUT, QueryStatus.UNKNOWN, QueryStatus.UNKNOWN_TO_SDK_VERSION ->
                        throw IntegrationException("CloudWatch", "the query ended ${answer.statusAsString()}")
                    else -> Unit
                }
                if (nanoTime() > deadline) {
                    stop(client, queryId)
                    throw IntegrationException("CloudWatch", "the query was still running after ${config.limits.timeoutSeconds} s and was stopped")
                }
                wait = minOf(wait * 2, LAST_WAIT)
            }
        } catch (e: SdkException) {
            queryId?.let { stop(client, it) }
            throw IntegrationException("CloudWatch", e.message ?: "the query failed", e)
        } catch (e: InterruptedException) {
            queryId?.let { stop(client, it) }
            Thread.currentThread().interrupt()
            throw IntegrationException("CloudWatch", "the query was interrupted and stopped", e)
        }
    }

    private fun stop(
        client: CloudWatchLogsClient,
        queryId: String,
    ) {
        // A query that ended meanwhile cannot be stopped: nothing to do.
        runCatching {
            client.stopQuery(StopQueryRequest.builder().queryId(queryId).build())
        }.onFailure { logger.debug { "cloudwatch: query $queryId not stopped: ${it.message}" } }
    }

    private fun minutes(span: Duration): String = if (span.toSeconds() < 60) "${span.toSeconds()} s" else "${span.toMinutes()} min"

    private companion object {
        const val FIRST_WAIT = 500L
        const val LAST_WAIT = 5_000L
        val CHECK_AGO: Duration = Duration.ofMinutes(10)
    }
}
