package com.synder.cruise.delivery.config

/** The fields a QA hand-over writes now, each with the Jira field that holds it. None: the hand-over is off. */
data class HandoverFields(
    val ids: Map<HandoverField, String>,
) {
    val on: Boolean get() = ids.isNotEmpty()

    operator fun contains(field: HandoverField): Boolean = field in ids

    companion object {
        val OFF = HandoverFields(emptyMap())
    }
}
