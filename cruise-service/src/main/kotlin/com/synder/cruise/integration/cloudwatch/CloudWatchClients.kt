package com.synder.cruise.integration.cloudwatch

import com.synder.cruise.integration.ConnectionClients
import com.synder.cruise.integration.CredentialResolver
import com.synder.cruise.integration.IntegrationKeys
import jakarta.annotation.PreDestroy
import java.time.Duration
import org.springframework.stereotype.Component
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider
import software.amazon.awssdk.regions.Region
import software.amazon.awssdk.services.cloudwatchlogs.CloudWatchLogsClient

/**
 * The CloudWatch Logs clients, one per region and key pair (`CLOUDWATCH_ACCESS_KEY_ID`, `CLOUDWATCH_SECRET_ACCESS_KEY`):
 * built when one is first needed — a client owns a connection pool — and kept per connection, so a project with keys of its
 * own never closes the client another project's query is using.
 */
@Component
open class CloudWatchClients(
    private val credentials: CredentialResolver,
) {
    private val clients = ConnectionClients<List<String>, CloudWatchLogsClient>(CONNECTIONS_KEPT) { it.close() }

    open fun client(region: String): CloudWatchLogsClient {
        val wanted =
            listOf(
                region,
                credentials.resolve(IntegrationKeys.CLOUDWATCH_ACCESS_KEY_ID),
                credentials.resolve(IntegrationKeys.CLOUDWATCH_SECRET_ACCESS_KEY),
            )
        return clients.get(wanted) { (inRegion, keyId, secret) ->
            CloudWatchLogsClient
                .builder()
                .region(Region.of(inRegion))
                .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create(keyId, secret)))
                .overrideConfiguration { it.apiCallTimeout(CALL_TIMEOUT) }
                .build()
        }
    }

    @PreDestroy
    fun close() {
        clients.closeAll()
    }

    companion object {
        private val CALL_TIMEOUT: Duration = Duration.ofSeconds(30)

        /** Key pairs whose clients are kept: more than an organization's projects use at once. */
        private const val CONNECTIONS_KEPT = 8
    }
}
