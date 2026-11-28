package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.docs.FullReworkDocuments
import com.synder.cruise.delivery.docs.PhaseDocumentStore
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.PhaseDocuments
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`

/**
 * A rework from IMPLEMENT keeps research/design/plan and throws away everything from IMPLEMENT on —
 * in the store as well, or the re-run starts by reading the attempt that was just discarded.
 */
class FullReworkDocsTest {
    private val store: PhaseDocumentStore = mock(PhaseDocumentStore::class.java)

    @Test
    fun `documents from the restarted phase onwards are deleted, earlier ones kept`() {
        `when`(store.enabled()).thenReturn(true)

        FullReworkDocuments.wipeFrom(store, "CRUISE-1", "backend", DeliveryPhase.IMPLEMENT)

        verify(store).delete("CRUISE-1", "backend", PhaseDocuments.of(DeliveryPhase.IMPLEMENT)!!)
        verify(store).delete("CRUISE-1", "backend", PhaseDocuments.of(DeliveryPhase.REVIEW)!!)
        verify(store).delete("CRUISE-1", "backend", PhaseDocuments.of(DeliveryPhase.TESTING)!!)
        verify(store, never()).delete("CRUISE-1", "backend", PhaseDocuments.of(DeliveryPhase.PLAN)!!)
        verify(store, never()).delete("CRUISE-1", "backend", PhaseDocuments.of(DeliveryPhase.RESEARCH)!!)
    }
}
