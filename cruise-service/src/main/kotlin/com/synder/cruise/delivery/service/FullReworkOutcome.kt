package com.synder.cruise.delivery.service

/** Result of a full rework: the destructive part always completes locally; remote leftovers are reported. */
data class FullReworkOutcome(
    val warnings: List<String>,
)
