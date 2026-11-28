package com.synder.cruise.integration.circleci

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.integration.CircleCiApiException
import com.synder.cruise.integration.ConnectionCheckFailed
import com.synder.cruise.integration.ConnectionTrouble
import com.synder.cruise.integration.CredentialResolver
import com.synder.cruise.integration.IntegrationHttp
import com.synder.cruise.integration.IntegrationKeys
import com.synder.cruise.integration.OutboundAddressRefused
import com.synder.cruise.integration.RetryHelper
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClient
import org.springframework.web.client.RestClientResponseException

@Component
class CircleCiClient(
    private val credentialResolver: CredentialResolver,
    private val objectMapper: ObjectMapper,
    http: IntegrationHttp,
) {
    /** Time-limited ([IntegrationHttp]): a CircleCI that takes the connection and never answers fails the call, not the thread. */
    private val restClient: RestClient = http.restClient().baseUrl(API_BASE).build()

    private fun token(): String = credentialResolver.resolve(IntegrationKeys.CIRCLECI_TOKEN)

    private fun authHeaders(): (HttpHeaders) -> Unit =
        { headers ->
            headers.set("Circle-Token", token())
            headers.accept = listOf(MediaType.APPLICATION_JSON)
        }

    // --- Pipelines ---

    fun getPipelines(
        projectSlug: String,
        branch: String? = null,
        limit: Int = 10,
    ): List<Pipeline> =
        retry("getPipelines") {
            val branchParam = if (branch != null) "&branch=$branch" else ""
            val nodes = getList("/project/$projectSlug/pipeline?mine=false$branchParam", limit)
            nodes.map {
                Pipeline(
                    id = it["id"].asText(),
                    number = it["number"].asLong(),
                    state = it["state"].asText(),
                    branch = it["vcs"]?.get("branch")?.asText(),
                    revision = it["vcs"]?.get("revision")?.takeUnless { n -> n.isNull }?.asText(),
                )
            }
        }

    // --- Workflows ---

    fun getWorkflows(pipelineId: String): List<Workflow> =
        retry("getWorkflows") {
            val nodes = getList("/pipeline/$pipelineId/workflow", 20)
            nodes.map {
                Workflow(
                    id = it["id"].asText(),
                    name = it["name"].asText(),
                    status = it["status"].asText(),
                    pipelineId = pipelineId,
                )
            }
        }

    fun getWorkflowJobs(workflowId: String): List<WorkflowJob> =
        retry("getWorkflowJobs") {
            val nodes = getList("/workflow/$workflowId/job", 50)
            nodes.map {
                WorkflowJob(
                    id = it["id"].asText(),
                    name = it["name"].asText(),
                    status = it["status"].asText(),
                    approvalRequestId = it["approval_request_id"]?.let { id -> if (id.isNull) null else id.asText() },
                    jobNumber = it["job_number"]?.takeUnless { n -> n.isNull }?.asLong(),
                )
            }
        }

    /**
     * The failed/errored tests of one job, as the runner reported them to CircleCI. First page only —
     * a digest never needs the full list, and the caller caps it anyway. Empty when the job publishes
     * no test results at all (lint/build steps), which the caller must not read as "nothing failed".
     */
    fun getJobFailedTests(
        projectSlug: String,
        jobNumber: Long,
    ): List<FailedTest> =
        retry("getJobFailedTests") {
            parseFailedTests(get("/project/$projectSlug/$jobNumber/tests"))
        }

    /** Constructs the CircleCI v2 project slug for a GitHub repo. */
    fun projectSlug(
        org: String,
        repo: String,
    ): String = "gh/$org/$repo"

    // --- Health ---

    /**
     * CircleCI's connection check, as the open project uses it. Returns when CircleCI accepts the token; throws
     * [ConnectionCheckFailed] with why not — no token set, a token it refuses, a CircleCI that does not answer — in a
     * sentence that says what to do ([ConnectionTrouble]).
     */
    fun check() {
        if (credentialResolver.resolveOrNull(IntegrationKeys.CIRCLECI_TOKEN) == null) {
            throw ConnectionCheckFailed(ConnectionTrouble.notSet(NAME, NAME, listOf("its API token")))
        }
        try {
            get("/me")
        } catch (e: OutboundAddressRefused) {
            throw e
        } catch (e: Exception) {
            throw ConnectionCheckFailed(ConnectionTrouble.of(NAME, NAME, e), e)
        }
    }

    /** Whether CircleCI answers ([check]), for a caller that needs no reason. */
    fun checkHealth(): Boolean =
        try {
            check()
            true
        } catch (_: Exception) {
            false
        }

    // --- HTTP helpers ---

    private fun get(path: String): JsonNode {
        val body =
            restClient
                .get()
                .uri(path)
                .headers(authHeaders())
                .retrieve()
                .body(String::class.java)
        return objectMapper.readTree(body)
    }

    private fun getList(
        path: String,
        limit: Int,
    ): List<JsonNode> {
        val tree = get(path)
        val items = tree["items"] ?: tree
        return if (items.isArray) items.toList().take(limit) else listOf(items)
    }

    private fun <T> retry(
        operation: String,
        block: () -> T,
    ): T =
        RetryHelper.withRetry(service = "CircleCI", maxAttempts = 3, delayMs = 2000) {
            try {
                block()
            } catch (e: RestClientResponseException) {
                throw CircleCiApiException("$operation failed (${e.statusCode}): ${e.responseBodyAsString}", e)
            }
        }

    companion object {
        /** CircleCI, as a sentence names it — and the card of its values. */
        private const val NAME = "CircleCI"
        private const val API_BASE = "https://circleci.com/api/v2"

        /** The failed/errored entries of a `/tests` response — "success" and "skipped" rows dropped. */
        internal fun parseFailedTests(node: JsonNode?): List<FailedTest> =
            (node?.get("items") ?: return emptyList())
                .filter { it["result"]?.asText() in setOf("failure", "error") }
                .map {
                    FailedTest(
                        classname = it["classname"]?.takeUnless { n -> n.isNull }?.asText()?.ifBlank { null },
                        name = it["name"]?.asText() ?: "(unnamed test)",
                        message = it["message"]?.takeUnless { n -> n.isNull }?.asText()?.ifBlank { null },
                    )
                }
    }
}
