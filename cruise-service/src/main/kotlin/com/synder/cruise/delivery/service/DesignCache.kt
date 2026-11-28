package com.synder.cruise.delivery.service

/**
 * Remembers what was behind a Figma link for a while, because the phases of one task ask for the same
 * design over and over — ANALYSIS, PLAN, IMPLEMENT, each repository of a multi-repo task — and every
 * fresh answer costs two requests from a budget of ten a minute.
 *
 * Time-bounded rather than version-checked: finding out the current version costs the very request the
 * cache exists to avoid. How long, and how many, is `sources.figma`'s cache setting, read on every use: as seeded,
 * half an hour — it covers a task's burst of phases, and is as long as an edit to a design is allowed to stay unseen —
 * and 200 entries, which are a few short strings each; the cap only guards against something runaway.
 */
internal class DesignCache(
    private val ttlMs: () -> Long,
    private val maxEntries: () -> Int,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private data class Entry(
        val at: Long,
        val value: CachedDesign,
    )

    private val entries = LinkedHashMap<String, Entry>()

    @Synchronized
    fun get(key: String): CachedDesign? {
        val entry = entries[key] ?: return null
        if (now() - entry.at > ttlMs()) {
            entries.remove(key)
            return null
        }
        return entry.value
    }

    @Synchronized
    fun put(
        key: String,
        value: CachedDesign,
    ) {
        entries.remove(key)
        while (entries.isNotEmpty() && entries.size >= maxEntries()) entries.remove(entries.keys.first())
        entries[key] = Entry(at = now(), value = value)
    }
}
