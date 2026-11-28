package com.synder.cruise.security

import java.time.Duration
import java.time.Instant
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** A value and its nonce open their item once, together, within the store's lifetime (ACME-1458). */
class OneTimeStoreTest {
    private var now = Instant.parse("2026-11-04T10:00:00Z")
    private val store = OneTimeStore<String>(Duration.ofMinutes(5)) { now }

    @Test
    fun `a value with its nonce opens its item once`() {
        val issued = store.issue("ada")

        assertThat(store.redeem(issued.value, issued.nonce)).isEqualTo("ada")
        assertThat(store.redeem(issued.value, issued.nonce)).isNull()
    }

    @Test
    fun `a wrong or missing nonce opens nothing and spends the value`() {
        val issued = store.issue("ada")
        assertThat(store.redeem(issued.value, "another")).isNull()
        assertThat(store.redeem(issued.value, issued.nonce)).isNull()

        val again = store.issue("ada")
        assertThat(store.redeem(again.value, null)).isNull()
        assertThat(store.redeem(again.value, again.nonce)).isNull()
    }

    @Test
    fun `a value expires with the store's lifetime`() {
        val issued = store.issue("ada")
        now = now.plus(Duration.ofMinutes(5)).plusSeconds(1)

        assertThat(store.redeem(issued.value, issued.nonce)).isNull()
    }

    /** A connection's return is sent to the page of its organization before the page redeems it: a peek spends nothing. */
    @Test
    fun `a peek tells the item of an open value and spends nothing, and tells nothing of a spent or expired one`() {
        val issued = store.issue("ada")

        assertThat(store.peek(issued.value)).isEqualTo("ada")
        assertThat(store.peek("unknown")).isNull()
        assertThat(store.redeem(issued.value, issued.nonce)).isEqualTo("ada")
        assertThat(store.peek(issued.value)).isNull()

        val later = store.issue("bea")
        now = now.plus(Duration.ofMinutes(5)).plusSeconds(1)
        assertThat(store.peek(later.value)).isNull()
    }

    @Test
    fun `values and nonces are distinct and unguessable`() {
        val one = store.issue("ada")
        val two = store.issue("ada")

        assertThat(setOf(one.value, one.nonce, two.value, two.nonce)).hasSize(4)
        assertThat(one.value).hasSizeGreaterThanOrEqualTo(43)
    }
}
