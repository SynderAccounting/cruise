package com.synder.cruise.audit

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** The note is a one-shot: whoever reads it clears it, so it can never leak into the next request. */
class AuditNoteTest {
    @Test
    fun `take returns the note once and then nothing`() {
        AuditNote.set("request changes ACME-7: backend only")
        assertEquals("request changes ACME-7: backend only", AuditNote.take())
        assertNull(AuditNote.take())
    }

    @Test
    fun `take on an untouched thread is null`() {
        assertNull(AuditNote.take())
    }

    @Test
    fun `the person a call acted for is a one-shot too, and apart from the note`() {
        AuditNote.actingFor("anna@acme.example")
        assertNull(AuditNote.take())
        assertEquals("anna@acme.example", AuditNote.takeActor())
        assertNull(AuditNote.takeActor())
    }
}
