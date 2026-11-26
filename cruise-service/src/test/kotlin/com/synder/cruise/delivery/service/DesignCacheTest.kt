package com.synder.cruise.delivery.service

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class DesignCacheTest {
    private var clock = 0L
    private val cache = DesignCache(ttlMs = { 1_000 }, maxEntries = { 3 }, now = { clock })

    private fun design(name: String) = CachedDesign(fileName = name, version = "v1", frames = emptyList())

    @Test
    fun `remembers what was put`() {
        cache.put("file#1:23", design("Checkout"))

        assertThat(cache.get("file#1:23")?.fileName).isEqualTo("Checkout")
    }

    @Test
    fun `forgets after the ttl`() {
        cache.put("file#1:23", design("Checkout"))
        clock += 1_001

        assertThat(cache.get("file#1:23")).isNull()
    }

    @Test
    fun `holds no more than the cap, oldest out first`() {
        cache.put("a", design("A"))
        cache.put("b", design("B"))
        cache.put("c", design("C"))
        cache.put("d", design("D"))

        assertThat(cache.get("a")).isNull()
        assertThat(cache.get("d")?.fileName).isEqualTo("D")
    }
}
