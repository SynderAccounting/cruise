package com.synder.cruise.delivery.external

/** One document the portal filed, e.g. `core/research.md`. */
data class WrittenDocument(
    val repo: String,
    val filename: String,
) {
    override fun toString(): String = "$repo/$filename"
}
