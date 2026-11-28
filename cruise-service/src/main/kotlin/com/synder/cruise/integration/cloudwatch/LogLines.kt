package com.synder.cruise.integration.cloudwatch

/** The lines a query found, oldest first — each masked and cut — and what it scanned to find them. */
data class LogLines(
    val lines: List<Pair<String, String>>,
    val matched: Long,
    val scannedRecords: Long,
    val scannedBytes: Long,
)
