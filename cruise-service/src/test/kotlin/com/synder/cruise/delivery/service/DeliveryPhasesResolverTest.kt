package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.domain.DeliveryPhase
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.ArgumentMatchers.anyMap
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mock
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.quality.Strictness

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class DeliveryPhasesResolverTest {
    @Mock lateinit var settings: DeliverySettingsResolver
    private lateinit var resolver: DeliveryPhasesResolver

    private fun stub(map: Map<String, List<String>>) {
        `when`(settings.getStringListMap(anyString(), anyMap())).thenReturn(map)
    }

    @BeforeEach fun setUp() {
        resolver = DeliveryPhasesResolver(settings)
    }

    /** An organization without QA: every task dev-tested — no QA phase, whatever the type or the label. */
    @Test fun `an organization without QA gets no QA phase for any issue`() {
        stub(mapOf("Bug" to listOf("PLAN", "IMPLEMENT", "REVIEW", "PREPARATION", "TESTING", "TEST_RESULT"), "Spike" to listOf("TESTING")))
        val noQa = mock(QaFeature::class.java)
        val resolver = DeliveryPhasesResolver(settings, noQa)

        assertEquals(listOf(DeliveryPhase.PLAN, DeliveryPhase.IMPLEMENT, DeliveryPhase.REVIEW), resolver.phasesFor("Bug"))
        assertEquals(listOf(DeliveryPhase.PLAN, DeliveryPhase.IMPLEMENT, DeliveryPhase.REVIEW), resolver.phasesFor("Bug", listOf("ui")))
        assertEquals(
            listOf(DeliveryPhase.RESEARCH, DeliveryPhase.DESIGN, DeliveryPhase.PLAN, DeliveryPhase.IMPLEMENT, DeliveryPhase.REVIEW),
            resolver.phasesFor("Spike"),
        )
    }

    @Test fun `override skips DESIGN`() {
        stub(mapOf("Bug" to listOf("RESEARCH", "PLAN", "IMPLEMENT", "REVIEW", "PREPARATION", "TESTING", "TEST_RESULT")))
        assertEquals(
            listOf(
                DeliveryPhase.RESEARCH,
                DeliveryPhase.PLAN,
                DeliveryPhase.IMPLEMENT,
                DeliveryPhase.REVIEW,
                DeliveryPhase.PREPARATION,
                DeliveryPhase.TESTING,
                DeliveryPhase.TEST_RESULT,
            ),
            resolver.phasesFor("Bug"),
        )
    }

    @Test fun `unknown type uses Default`() {
        stub(mapOf("Default" to listOf("RESEARCH", "IMPLEMENT")))
        assertEquals(listOf(DeliveryPhase.RESEARCH, DeliveryPhase.IMPLEMENT), resolver.phasesFor("Story"))
    }

    @Test fun `no config falls back to full set`() {
        stub(emptyMap())
        assertEquals(DeliveryPhase.entries.filter { it != DeliveryPhase.DONE }, resolver.phasesFor("Bug"))
    }

    @Test fun `order is canonical and IMPLEMENT is not forced when omitted`() {
        stub(mapOf("Default" to listOf("TESTING", "RESEARCH")))
        assertEquals(listOf(DeliveryPhase.RESEARCH, DeliveryPhase.TESTING), resolver.phasesFor(null))
    }

    @Test fun `a research-only override keeps just RESEARCH`() {
        stub(mapOf("Spike" to listOf("RESEARCH")))
        assertEquals(listOf(DeliveryPhase.RESEARCH), resolver.phasesFor("Spike"))
    }

    @Test fun `all-invalid names fall back to the full set`() {
        stub(mapOf("Default" to listOf("NONSENSE")))
        assertEquals(DeliveryPhase.entries.filter { it != DeliveryPhase.DONE }, resolver.phasesFor(null))
    }

    @Test fun `a dev-tested issue loses every QA phase`() {
        stub(emptyMap())
        `when`(settings.getString(DeliverySettingKeys.QA_DEV_TESTING_LABEL, ""))
            .thenReturn("dev.testing")
        assertEquals(
            listOf(
                DeliveryPhase.RESEARCH,
                DeliveryPhase.DESIGN,
                DeliveryPhase.PLAN,
                DeliveryPhase.IMPLEMENT,
                DeliveryPhase.REVIEW,
            ),
            resolver.phasesFor("Bug", listOf("AI", "dev.testing")),
        )
    }

    @Test fun `an issue without the label keeps its QA phases`() {
        stub(emptyMap())
        `when`(settings.getString(DeliverySettingKeys.QA_DEV_TESTING_LABEL, ""))
            .thenReturn("dev.testing")
        assertEquals(DeliveryPhase.entries.filter { it != DeliveryPhase.DONE }, resolver.phasesFor("Bug", listOf("AI")))
    }

    @Test fun `no configured label means the feature is off`() {
        stub(emptyMap())
        `when`(settings.getString(DeliverySettingKeys.QA_DEV_TESTING_LABEL, ""))
            .thenReturn("")
        assertEquals(DeliveryPhase.entries.filter { it != DeliveryPhase.DONE }, resolver.phasesFor("Bug", listOf("dev.testing")))
    }

    /** Dropping QA must never leave a task with nothing to run — the type's own list wins over the label. */
    @Test fun `a QA-only issue type keeps its phases even when dev-tested`() {
        stub(mapOf("Chore" to listOf("TESTING", "TEST_RESULT")))
        `when`(settings.getString(DeliverySettingKeys.QA_DEV_TESTING_LABEL, ""))
            .thenReturn("dev.testing")
        assertEquals(
            listOf(DeliveryPhase.TESTING, DeliveryPhase.TEST_RESULT),
            resolver.phasesFor("Chore", listOf("dev.testing")),
        )
    }
}
