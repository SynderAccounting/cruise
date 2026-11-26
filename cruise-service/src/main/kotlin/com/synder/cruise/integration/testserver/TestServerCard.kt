package com.synder.cruise.integration.testserver

import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import com.fasterxml.jackson.databind.JsonNode

/** One test server of the report: its number, what is deployed on it and for which issues. */
@JsonIgnoreProperties(ignoreUnknown = true)
data class TestServerCard(
    val number: Int,
    val status: String? = null,
    val infraStatus: String? = null,
    val failedDeployments: List<String> = emptyList(),
    val deployedRepos: Map<String, String> = emptyMap(),
    // Kept raw: the shape of a server's tasks is not part of the contract — it is only searched
    // for the issue key.
    val tasks: JsonNode? = null,
    val prTitle: String? = null,
)
