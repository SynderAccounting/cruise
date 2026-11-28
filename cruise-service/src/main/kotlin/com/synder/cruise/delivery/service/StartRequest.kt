package com.synder.cruise.delivery.service

import com.fasterxml.jackson.core.type.TypeReference
import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.delivery.domain.DeliveryPhase

/**
 * What a local start accepted on a request hands to the worker that prepares it: everything it needs that the task does
 * not say. Kept on the task while the start has not launched ([com.synder.cruise.delivery.domain.DeliveryTask.startRequest]),
 * so that Retry & continue on a start whose preparation failed sends that start again — its Request Changes text, its
 * brief, its start hooks — instead of continuing a session that never ran.
 */
internal data class StartRequest(
    val phase: DeliveryPhase,
    val guidance: PhaseGuidance?,
    val expertMode: Boolean,
    val runPreStartHooks: Boolean,
    val continueMode: Boolean,
    /** A fresh IMPLEMENT first removes from GitHub an external attempt a full rework discarded. */
    val clearsDiscardedAttempts: Boolean,
) {
    /** The JSON the task keeps: plain values, so nothing depends on a Kotlin module being wired into Jackson. */
    fun encode(): String =
        mapper.writeValueAsString(
            mapOf(
                "phase" to phase.name,
                "mode" to if (continueMode) MODE_CONTINUE else MODE_FRESH,
                "guidance" to guidance?.let { mapOf("kind" to it.kind.name, "text" to it.text) },
                "runPreStartHooks" to runPreStartHooks,
                "expertMode" to expertMode,
                "clearsDiscardedAttempts" to clearsDiscardedAttempts,
            ),
        )

    companion object {
        private const val MODE_FRESH = "FRESH"
        private const val MODE_CONTINUE = "CONTINUE"

        private val mapper = ObjectMapper()
        private val asMap = object : TypeReference<Map<String, Any?>>() {}

        /** The start [json] describes; null for none, and for anything this version cannot read as one. */
        fun decode(json: String?): StartRequest? {
            if (json.isNullOrBlank()) return null
            return runCatching {
                val map = mapper.readValue(json, asMap)
                val guidance =
                    (map["guidance"] as? Map<*, *>)?.let { g ->
                        PhaseGuidance(g["text"] as String, PhaseGuidance.Kind.valueOf(g["kind"] as String))
                    }
                StartRequest(
                    phase = DeliveryPhase.valueOf(map["phase"] as String),
                    guidance = guidance,
                    expertMode = map["expertMode"] as Boolean,
                    runPreStartHooks = map["runPreStartHooks"] as Boolean,
                    continueMode = map["mode"] == MODE_CONTINUE,
                    clearsDiscardedAttempts = map["clearsDiscardedAttempts"] as Boolean,
                )
            }.getOrNull()
        }
    }
}
