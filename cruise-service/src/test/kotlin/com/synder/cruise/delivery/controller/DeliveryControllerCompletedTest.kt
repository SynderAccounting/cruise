package com.synder.cruise.delivery.controller

import java.time.LocalDate
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.http.HttpStatus
import org.springframework.web.server.ResponseStatusException

/**
 * The list's `completed` filter — a month (`YYYY-MM`) or days (`YYYY-MM-DD..YYYY-MM-DD`), which a month or a week of the
 * Dashboard's "Over time" links to. Parsed by hand so a bad value answers a readable 400 rather than the bare 500 a failed
 * type bind produces.
 */
class DeliveryControllerCompletedTest {
    private fun day(iso: String) = LocalDate.parse(iso)

    @Test
    fun `no value, or an empty one, is no filter`() {
        assertNull(DeliveryController.completedOf(null))
        assertNull(DeliveryController.completedOf(""))
        assertNull(DeliveryController.completedOf("  "))
    }

    @Test
    fun `a year and a month is every day of that month`() {
        assertEquals(day("2026-09-01")..day("2026-09-30"), DeliveryController.completedOf("2026-09"))
        assertEquals(day("2025-12-01")..day("2025-12-31"), DeliveryController.completedOf(" 2025-12 "))
    }

    @Test
    fun `two days are those days and every one between them`() {
        assertEquals(day("2026-07-15")..day("2026-07-31"), DeliveryController.completedOf("2026-07-15..2026-07-31"))
        assertEquals(day("2026-11-19")..day("2026-11-19"), DeliveryController.completedOf("2026-11-19..2026-11-19"))
    }

    @Test
    fun `anything else is refused, naming what was sent and what is expected`() {
        listOf("2026-9", "2026-13", "Sep 2026", "2026-09-01", "2026-09-31..2026-10-02", "2026-10-02..2026-09-01").forEach { raw ->
            val ex = assertThrows(ResponseStatusException::class.java) { DeliveryController.completedOf(raw) }

            assertEquals(HttpStatus.BAD_REQUEST, ex.statusCode, raw)
            assertTrue(ex.reason!!.contains("\"$raw\""), "the refusal names the value: ${ex.reason}")
            assertTrue(ex.reason!!.contains("YYYY-MM-DD..YYYY-MM-DD"), "the refusal names the format: ${ex.reason}")
        }
    }
}
