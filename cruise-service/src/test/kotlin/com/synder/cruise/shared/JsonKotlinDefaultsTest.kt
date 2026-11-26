package com.synder.cruise.shared

import com.synder.cruise.delivery.dto.ChatApproveRequest
import com.synder.cruise.delivery.dto.QaStartRequest
import com.synder.cruise.delivery.dto.StartQaRequest
import org.assertj.core.api.Assertions.assertThatCode
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.context.ActiveProfiles
import tools.jackson.databind.json.JsonMapper

/**
 * The web layer must honour Kotlin default parameter values. Without the Kotlin module registered on the
 * mapper Spring actually uses, a body that simply omits an optional field is rejected — and for a primitive
 * (`Boolean`) it does not even default to false, it fails outright:
 *
 *   Cannot map `null` into type `boolean` … ChatApproveRequest["attachSummary"]
 *
 * That is how `{"action":"START_PHASE"}` — a body the UI has always sent — turned into "An internal error
 * occurred" before the controller was ever entered. This test pins the whole wiring, not one DTO.
 */
@SpringBootTest
@ActiveProfiles("test")
@Tag("integration")
class JsonKotlinDefaultsTest {
    @Autowired
    lateinit var jsonMapper: JsonMapper

    @Test
    fun `a body that omits every optional field deserializes on its defaults`() {
        val req = jsonMapper.readValue("""{"action":"START_PHASE"}""", ChatApproveRequest::class.java)

        assertEquals("START_PHASE", req.action)
        assertFalse(req.attachSummary, "an absent primitive takes its Kotlin default")
        assertNull(req.title)
        assertNull(req.description)
        assertNull(req.fields)
    }

    /**
     * The two Start QA bodies keep what they do not know, read through the mapper the web layer uses: a server named by a
     * field this portal does not know must be refused with that field's name, never read past — read past, the deploy goes
     * to a server picked for the caller.
     */
    @Test
    fun `a Start QA body with a field it does not know is refused by that field's name`() {
        val known = jsonMapper.readValue("""{"mode":"AUTO","testServerNumber":3}""", StartQaRequest::class.java)
        assertEquals(3, known.testServerNumber)
        assertThatCode { known.refuseUnknown("Start QA", "mode and testServerNumber") }.doesNotThrowAnyException()

        val stale = jsonMapper.readValue("""{"mode":"AUTO","serverNo":3,"another":true}""", StartQaRequest::class.java)
        assertNull(stale.testServerNumber)
        assertThatThrownBy { stale.refuseUnknown("Start QA", "mode and testServerNumber") }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessage("Start QA does not take another, serverNo: it takes mode and testServerNumber. Update the client that sent the request.")

        val agents = jsonMapper.readValue("""{"serverNo":3}""", QaStartRequest::class.java)
        assertThatThrownBy { agents.refuseUnknown("The QA start", "testServerNumber") }.hasMessageContaining("does not take serverNo")
        assertThatCode { jsonMapper.readValue("{}", QaStartRequest::class.java).refuseUnknown("The QA start", "testServerNumber") }
            .doesNotThrowAnyException()
    }
}
