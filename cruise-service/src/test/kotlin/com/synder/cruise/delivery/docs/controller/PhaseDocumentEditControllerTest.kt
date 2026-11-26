package com.synder.cruise.delivery.docs.controller

import com.synder.cruise.delivery.docs.DocumentEditOutcome
import com.synder.cruise.delivery.docs.PhaseDocumentEditor
import com.synder.cruise.delivery.dto.PhaseDocumentEditRequest
import com.synder.cruise.delivery.service.TaskActionGuard
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito
import org.springframework.security.authentication.TestingAuthenticationToken
import org.springframework.security.core.context.SecurityContextHolder

class PhaseDocumentEditControllerTest {
    private val id = UUID.randomUUID()
    private val edits = mutableListOf<String>()
    private val stale = "The portal's working copy of core still has the old plan.md (its fetch did not bring the commit)"

    private val guard = Mockito.mock(TaskActionGuard::class.java)

    private val editor: PhaseDocumentEditor =
        Mockito.mock(PhaseDocumentEditor::class.java) { call ->
            if (call.method.name == "edit") {
                edits += "${call.arguments[1]}|${call.arguments[2]}|${call.arguments[3]}|${call.arguments[4]}|${call.arguments[5]}"
                DocumentEditOutcome(listOf("GitHub", "store"), listOf(stale))
            } else {
                null
            }
        }

    @AfterEach
    fun signOut() = SecurityContextHolder.clearContext()

    @Test
    fun `an edit is made in the caller's name and answers where the text went, with the editor's warnings`() {
        SecurityContextHolder.getContext().authentication = TestingAuthenticationToken("kate@acme.example", "x")

        val answer = PhaseDocumentEditController(editor, guard).edit(id, "plan", "core", PhaseDocumentEditRequest("new", "abc"))

        assertThat(edits).containsExactly("PLAN|core|new|abc|kate@acme.example")
        assertThat(answer.writtenTo).containsExactly("GitHub", "store")
        assertThat(answer.warnings).containsExactly(stale)
    }

    @Test
    fun `a phase there is none of is a bad request, echoing a hundred characters of it at most`() {
        SecurityContextHolder.getContext().authentication = TestingAuthenticationToken("kate@acme.example", "x")

        assertThatThrownBy { PhaseDocumentEditController(editor, guard).edit(id, "lunch", "core", PhaseDocumentEditRequest("x", "y")) }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessage("There is no phase lunch")
        assertThatThrownBy { PhaseDocumentEditController(editor, guard).edit(id, "x".repeat(5000), "core", PhaseDocumentEditRequest("x", "y")) }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessage("There is no phase ${"x".repeat(100)}")
        assertThat(edits).isEmpty()
    }
}
