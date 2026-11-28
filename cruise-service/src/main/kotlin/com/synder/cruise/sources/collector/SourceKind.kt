package com.synder.cruise.sources.collector

/** A kind of source an agent's run may ask for, and what its `ref` names. */
data class SourceKind(
    val kind: String,
    val ref: String,
)
