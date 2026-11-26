package com.synder.cruise.integration.cloudwatch

import com.synder.cruise.integration.CredentialResolver
import com.synder.cruise.sources.ExampleSources
import com.synder.cruise.sources.sourceSettingsOf
import java.time.Instant
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.Mockito
import software.amazon.awssdk.services.cloudwatchlogs.CloudWatchLogsClient
import software.amazon.awssdk.services.cloudwatchlogs.model.GetQueryResultsRequest
import software.amazon.awssdk.services.cloudwatchlogs.model.GetQueryResultsResponse
import software.amazon.awssdk.services.cloudwatchlogs.model.QueryStatistics
import software.amazon.awssdk.services.cloudwatchlogs.model.QueryStatus
import software.amazon.awssdk.services.cloudwatchlogs.model.ResultField
import software.amazon.awssdk.services.cloudwatchlogs.model.StartQueryRequest
import software.amazon.awssdk.services.cloudwatchlogs.model.StartQueryResponse
import software.amazon.awssdk.services.cloudwatchlogs.model.StopQueryRequest
import software.amazon.awssdk.services.cloudwatchlogs.model.StopQueryResponse

/** Logs Insights under the section's limits, over a fake AWS client: the window, the poll, the stop, the masks. */
class CloudWatchLogsReaderTest {
    private val sources = sourceSettingsOf(ExampleSources.values)
    private val config = sources.cloudwatchSection()!!
    private val start = Instant.parse("2026-08-16T20:30:20Z")

    /** What the fake client was asked, and the statuses its polls answer, in turn — the last one for good. */
    private val started = mutableListOf<StartQueryRequest>()
    private val stopped = mutableListOf<String>()
    private var statuses = mutableListOf(QueryStatus.RUNNING, QueryStatus.COMPLETE)

    private val client: CloudWatchLogsClient =
        Mockito.mock(CloudWatchLogsClient::class.java) { call ->
            when (val request = call.arguments.firstOrNull()) {
                is StartQueryRequest -> {
                    started += request
                    StartQueryResponse.builder().queryId("q-1").build()
                }
                is GetQueryResultsRequest -> {
                    val status = if (statuses.size > 1) statuses.removeAt(0) else statuses.single()
                    GetQueryResultsResponse
                        .builder()
                        .status(status)
                        .results(
                            row("2026-08-16 20:30:25.000", "newest: token=abc123 for kate@acme.example"),
                            row("2026-08-16 20:30:21.000", "oldest"),
                        ).statistics(
                            QueryStatistics
                                .builder()
                                .recordsMatched(2.0)
                                .recordsScanned(40.0)
                                .bytesScanned(4096.0)
                                .build(),
                        ).build()
                }
                is StopQueryRequest -> {
                    stopped += request.queryId()
                    StopQueryResponse.builder().success(true).build()
                }
                else -> null
            }
        }

    private fun row(
        moment: String,
        message: String,
    ) = listOf(
        ResultField
            .builder()
            .field("@timestamp")
            .value(moment)
            .build(),
        ResultField
            .builder()
            .field("@message")
            .value(message)
            .build(),
    )

    private var clock = 0L

    private fun reader() =
        CloudWatchLogsReader(
            object : CloudWatchClients(Mockito.mock(CredentialResolver::class.java)) {
                override fun client(region: String) = client
            },
            sources,
        ).apply {
            sleep = { clock += it * 1_000_000 }
            nanoTime = { clock }
        }

    @Test
    fun `the lines come oldest first, masked, with what the query scanned`() {
        val found = reader().lines(config, "app-worker", "fields @message", start, start.plusSeconds(60))

        assertThat(found.lines).containsExactly(
            "2026-08-16 20:30:21.000" to "oldest",
            "2026-08-16 20:30:25.000" to "newest: token=<secret> for k***@acme.example",
        )
        assertThat(found.matched).isEqualTo(2)
        assertThat(found.scannedBytes).isEqualTo(4096)
        val request = started.single()
        assertThat(request.logGroupName()).isEqualTo("app-worker")
        assertThat(request.startTime()).isEqualTo(start.epochSecond)
        assertThat(request.limit()).isEqualTo(1000)
    }

    @Test
    fun `a window over the section's limit is not queried at all`() {
        assertThatThrownBy { reader().lines(config, "app-worker", "fields @message", start, start.plusSeconds(16 * 60)) }
            .isInstanceOf(WindowTooLong::class.java)
            .hasMessageContaining("the window is 16 min, over the 15 min a query may scan")
        assertThat(started).isEmpty()
    }

    @Test
    fun `a query still running after the timeout is stopped`() {
        statuses = mutableListOf(QueryStatus.RUNNING)

        assertThatThrownBy { reader().lines(config, "app-worker", "fields @message", start, start.plusSeconds(60)) }
            .hasMessageContaining("the query was still running after 60 s and was stopped")
        assertThat(stopped).containsExactly("q-1")
    }

    @Test
    fun `a query that failed says so`() {
        statuses = mutableListOf(QueryStatus.FAILED)

        assertThatThrownBy { reader().lines(config, "app-worker", "fields @message", start, start.plusSeconds(60)) }
            .hasMessageContaining("the query ended Failed")
    }

    @Test
    fun `the connection test queries one second of every log group`() {
        reader().check()

        assertThat(started.map { it.logGroupName() }).containsExactly("app-worker")
        assertThat(started.single().endTime() - started.single().startTime()).isEqualTo(1)
    }
}
