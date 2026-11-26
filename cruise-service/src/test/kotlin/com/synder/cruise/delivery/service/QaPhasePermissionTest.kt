package com.synder.cruise.delivery.service

import com.synder.cruise.security.domain.Roles
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Who may press Start QA. QA owns it; a developer gets in only when the issue is labelled for dev testing,
 * which is how a team says "this one you can test yourself" without handing everyone the QA role.
 *
 * One function, used both by the service that enforces it and by the DTO the card reads — a second copy of
 * this rule in the UI would drift, and the button would offer what the backend refuses.
 */
class QaPhasePermissionTest {
    private val label = "dev.testing"

    @Test
    fun `QA may always start it`() {
        assertThat(QaPhasePermission.allowed(setOf(Roles.USER, Roles.QA), labels = emptyList(), devTestingLabel = label)).isTrue()
    }

    @Test
    fun `an admin may always start it`() {
        assertThat(QaPhasePermission.allowed(setOf(Roles.MANAGER), labels = emptyList(), devTestingLabel = label)).isTrue()
    }

    @Test
    fun `a developer without the label may not`() {
        assertThat(
            QaPhasePermission.allowed(setOf(Roles.USER, Roles.DEVELOPER), labels = listOf("AI", "backend"), devTestingLabel = label),
        ).isFalse()
    }

    @Test
    fun `a developer may when the issue carries the label`() {
        assertThat(
            QaPhasePermission.allowed(setOf(Roles.USER, Roles.DEVELOPER), labels = listOf("AI", "dev.testing"), devTestingLabel = label),
        ).isTrue()
    }

    /** Jira label casing is what somebody typed once; the setting should not have to match it exactly. */
    @Test
    fun `the label match ignores case and surrounding space`() {
        assertThat(
            QaPhasePermission.allowed(setOf(Roles.DEVELOPER), labels = listOf("dev.testing"), devTestingLabel = "  Dev.Testing "),
        ).isTrue()
    }

    /** An unset label must not turn into "everyone can start QA" via an empty-string match. */
    @Test
    fun `a blank configured label opens nothing`() {
        assertThat(QaPhasePermission.allowed(setOf(Roles.DEVELOPER), labels = listOf(""), devTestingLabel = "")).isFalse()
        assertThat(QaPhasePermission.allowed(setOf(Roles.DEVELOPER), labels = listOf("dev.testing"), devTestingLabel = " ")).isFalse()
    }

    @Test
    fun `the reason names the label so the operator knows what to add`() {
        val reason = QaPhasePermission.refusal(devTestingLabel = label)

        assertThat(reason).contains("dev.testing")
        assertThat(reason.lowercase()).contains("qa")
    }

    /** The same rule refuses two different actions, and the message has to say which one. */
    @Test
    fun `the reason names the action it refused`() {
        assertThat(QaPhasePermission.refusal(label, action = "Approving the QA phase")).startsWith("Approving the QA phase")
        assertThat(QaPhasePermission.refusal(label)).startsWith("Starting QA")
    }

    @Test
    fun `devTested matches the configured label regardless of role, case and padding`() {
        assertTrue(QaPhasePermission.devTested(listOf("AI", " Dev.Testing "), "dev.testing"))
        assertFalse(QaPhasePermission.devTested(listOf("AI"), "dev.testing"))
    }

    @Test
    fun `devTested is false when no label is configured`() {
        assertFalse(QaPhasePermission.devTested(listOf("dev.testing"), null))
        assertFalse(QaPhasePermission.devTested(listOf("dev.testing"), "   "))
    }
}
