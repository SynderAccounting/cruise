package com.synder.cruise.delivery.docs

import com.synder.cruise.delivery.dto.PhaseDocumentResponse
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class DocumentHashTest {
    @Test
    fun `a document's hash is the SHA-256 of its text, in hex`() {
        assertThat(DocumentHash.of("")).isEqualTo("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855")
        assertThat(DocumentHash.of("abc")).isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad")
    }

    @Test
    fun `every document the tab shows carries the hash of its text`() {
        val doc = PhaseDocumentResponse(phase = "RESEARCH", fileName = "research.md", content = "abc", repo = "core")

        assertThat(doc.contentHash).isEqualTo(DocumentHash.of("abc"))
    }
}
