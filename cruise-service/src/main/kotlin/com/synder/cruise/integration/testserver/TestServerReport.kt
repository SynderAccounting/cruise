package com.synder.cruise.integration.testserver

import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import com.fasterxml.jackson.databind.JsonNode
import java.time.Instant

/**
 * What the application that manages the test servers answers the status call with: its servers by what they are doing, and
 * the issues waiting for one. A field it adds is read past.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
data class TestServerReport(
    val activelyTesting: List<TestServerCard> = emptyList(),
    val readyForProd: List<TestServerCard> = emptyList(),
    val needsAttention: List<TestServerCard> = emptyList(),
    val available: List<TestServerCard> = emptyList(),
    val queuedForTest: List<JsonNode> = emptyList(),
    val lastSyncedAt: Instant? = null,
)
