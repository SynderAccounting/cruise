package com.synder.cruise.integration.cloudwatch

import com.synder.cruise.integration.CredentialResolver
import com.synder.cruise.integration.IntegrationKeys
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mockito

/** A project with CloudWatch keys of its own: the work going back and forth between projects rebuilds and closes no client. */
class CloudWatchClientsTest {
    private val keys =
        mutableMapOf(IntegrationKeys.CLOUDWATCH_ACCESS_KEY_ID to "AKIA-WEB", IntegrationKeys.CLOUDWATCH_SECRET_ACCESS_KEY to "web-secret")
    private val credentials = Mockito.mock(CredentialResolver::class.java) { keys[it.getArgument<String>(0)] }

    private fun use(
        keyId: String,
        secret: String,
    ) {
        keys[IntegrationKeys.CLOUDWATCH_ACCESS_KEY_ID] = keyId
        keys[IntegrationKeys.CLOUDWATCH_SECRET_ACCESS_KEY] = secret
    }

    @Test
    fun `two key pairs in turn each keep their client`() {
        val clients = CloudWatchClients(credentials)
        try {
            val web = clients.client("us-west-2")
            use("AKIA-API", "api-secret")
            val api = clients.client("us-west-2")
            use("AKIA-WEB", "web-secret")

            assertThat(api).isNotSameAs(web)
            assertThat(clients.client("us-west-2")).isSameAs(web)
            assertThat(clients.client("eu-west-1")).isNotSameAs(web)
        } finally {
            clients.close()
        }
    }
}
