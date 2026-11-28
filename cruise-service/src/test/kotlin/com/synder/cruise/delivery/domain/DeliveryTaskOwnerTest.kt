package com.synder.cruise.delivery.domain

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Who owns a task's GitHub identity.
 *
 * Ownership decides whose GitHub account every later PR, push and review request of this task carries, so it
 * is deliberately sticky: the person who first drives the task keeps it. These tests pin that against the
 * obvious-looking "claim on every action", which used to move a task to whoever merely pressed Approve.
 */
class DeliveryTaskOwnerTest {
    private fun task(operator: String? = null) = DeliveryTask(issueKey = "ACME-1", operatorEmail = operator)

    @Test
    fun `the first person to drive the task becomes its owner`() {
        val t = task()

        assertTrue(t.claimOperator("dev@acme.example"), "a first claim changes the task, and is worth logging")
        assertEquals("dev@acme.example", t.operatorEmail)
    }

    @Test
    fun `a second person driving the same task does not take it over`() {
        val t = task(operator = "dev@acme.example")

        assertFalse(t.claimOperator("lead@acme.example"))
        assertEquals("dev@acme.example", t.operatorEmail, "the whole task's GitHub work stays on one account")
    }

    @Test
    fun `re-claiming by the owner is not a change`() {
        val t = task(operator = "dev@acme.example")

        assertFalse(t.claimOperator("dev@acme.example"), "nothing happened — no log line, no save-worthy diff")
        assertEquals("dev@acme.example", t.operatorEmail)
    }

    @Test
    fun `a background thread with no authenticated user leaves the owner alone`() {
        val t = task(operator = "dev@acme.example")

        assertFalse(t.claimOperator(null), "the autopilot's own advance must not hand the task back to the bot")
        assertEquals("dev@acme.example", t.operatorEmail)
    }

    @Test
    fun `an actor that is not a person never becomes the owner`() {
        val t = task()

        assertFalse(t.claimOperator("jira-sync"))
        assertNull(t.operatorEmail, "a service account owns nothing — the Jira assignee is the fallback instead")
    }

    @Test
    fun `a blank recorded owner is no owner, so the next person can claim`() {
        val t = task(operator = "   ")

        assertTrue(t.claimOperator("dev@acme.example"))
        assertEquals("dev@acme.example", t.operatorEmail)
    }

    @Test
    fun `the claimed address is stored trimmed`() {
        val t = task()

        t.claimOperator("  dev@acme.example  ")

        assertEquals("dev@acme.example", t.operatorEmail, "a stray space would miss the user lookup and mean the bot")
    }

    /**
     * "Started by" answers who set this task in motion. Until a phase runs that is whoever created it —
     * `jira-sync` for a synced task, which is nobody — so the first person to launch a phase claims it, once.
     */
    @Test
    fun `the first person to launch a phase becomes the task's starter`() {
        val t = DeliveryTask(issueKey = "ACME-1", startedBy = "jira-sync")

        assertTrue(t.claimStarter("dev@acme.example"), "worth a save: the card now names a person")
        assertEquals("dev@acme.example", t.startedBy)
    }

    @Test
    fun `a later launch by someone else does not rewrite the starter`() {
        val t = DeliveryTask(issueKey = "ACME-1", startedBy = "dev@acme.example")

        assertFalse(t.claimStarter("lead@acme.example"))
        assertEquals("dev@acme.example", t.startedBy, "recorded once, then left alone")
    }

    @Test
    fun `a person who created the task keeps the credit`() {
        val t = DeliveryTask(issueKey = "ACME-1", startedBy = "pm@acme.example")

        assertFalse(t.claimStarter("dev@acme.example"))
        assertEquals("pm@acme.example", t.startedBy)
    }

    @Test
    fun `a service account or a background thread claims nothing`() {
        val synced = DeliveryTask(issueKey = "ACME-1", startedBy = "jira-sync")

        assertFalse(synced.claimStarter("jira-sync"), "a service account is not a person")
        assertFalse(synced.claimStarter(null), "no authenticated user on schedulers and callbacks")
        assertEquals("jira-sync", synced.startedBy)
    }

    @Test
    fun `an unstarted task with no creator recorded can still be claimed`() {
        val t = DeliveryTask(issueKey = "ACME-1", startedBy = null)

        assertTrue(t.claimStarter("  dev@acme.example  "))
        assertEquals("dev@acme.example", t.startedBy, "stored trimmed, like the owner")
    }
}
