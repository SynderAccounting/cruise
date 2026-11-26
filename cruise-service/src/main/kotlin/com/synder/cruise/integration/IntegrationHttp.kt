package com.synder.cruise.integration

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import java.time.Duration
import org.springframework.http.client.ClientHttpRequestFactory
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClient

/**
 * The transport of the Jira, GitHub, Figma, CircleCI and test server clients. A connection must open within
 * `delivery.http-connect-timeout-seconds` (default 10) and the whole answer arrive within
 * `delivery.http-read-timeout-seconds` (default 120), or the request fails as an I/O error the clients' retries handle.
 * Without a limit, a server that takes the connection and never answers holds the calling thread (on a phase start, the task
 * and a session slot) for good. The limits are read per request, so a changed setting applies without a restart.
 *
 * The JDK client is chosen explicitly: RestClient's detection picks Apache HttpClient 5 (on the classpath via the S3 SDK),
 * which waits forever. Redirects are not followed, so no credential header travels on to wherever a 3xx points.
 *
 * Every request, each same-host hop a client follows itself included, is first held to [OutboundAddressPolicy]: an
 * organization that is not exempt reaches public https addresses only, and a refused one is never connected to.
 * [settings] is null only in tests that build one by hand.
 */
@Component
class IntegrationHttp(
    private val settings: DeliverySettingsResolver? = null,
    private val addresses: OutboundAddressPolicy,
) {
    val requestFactory: ClientHttpRequestFactory = TimeLimitedRequestFactory(guard = { uri -> addresses.check(uri) }, timeouts = ::timeouts)

    /** A RestClient builder on [requestFactory]; every call is a new builder. */
    fun restClient(): RestClient.Builder = RestClient.builder().requestFactory(requestFactory)

    /** The limits in force now; the default for a setting that is unset or not above zero. */
    fun timeouts(): HttpTimeouts =
        HttpTimeouts(
            connect = seconds(DeliverySettingKeys.HTTP_CONNECT_TIMEOUT_SECONDS, DEFAULT_CONNECT_TIMEOUT_SECONDS),
            read = seconds(DeliverySettingKeys.HTTP_READ_TIMEOUT_SECONDS, DEFAULT_READ_TIMEOUT_SECONDS),
        )

    private fun seconds(
        key: String,
        default: Long,
    ): Duration = Duration.ofSeconds(settings?.getLong(key, default)?.takeIf { it > 0 } ?: default)

    companion object {
        const val DEFAULT_CONNECT_TIMEOUT_SECONDS = 10L
        const val DEFAULT_READ_TIMEOUT_SECONDS = 120L
    }
}
