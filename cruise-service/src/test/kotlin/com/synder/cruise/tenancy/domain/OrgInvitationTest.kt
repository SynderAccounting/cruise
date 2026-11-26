package com.synder.cruise.tenancy.domain

import java.time.Duration
import java.time.Instant
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** An invitation's status: a PENDING one past its expiry reads as EXPIRED, whether that is written yet or not. */
class OrgInvitationTest {
    private val now = Instant.parse("2026-10-28T10:00:00Z")

    private fun invitation(expiresAt: Instant) =
        OrgInvitation(orgId = UUID.randomUUID(), email = "jordan@example.com", tokenHash = "0".repeat(64), expiresAt = expiresAt)

    @Test
    fun `a pending invitation is open until its expiry, and expired from it on`() {
        val invitation = invitation(now.plus(OrgInvitation.LIFETIME))

        assertThat(invitation.statusAt(now)).isEqualTo(InvitationStatus.PENDING)
        assertThat(invitation.isOpenAt(now.plus(Duration.ofDays(6)))).isTrue()
        assertThat(invitation.statusAt(now.plus(OrgInvitation.LIFETIME))).isEqualTo(InvitationStatus.EXPIRED)
        assertThat(invitation.isOpenAt(now.plus(Duration.ofDays(8)))).isFalse()
        assertThat(invitation.status).describedAs("reading writes nothing").isEqualTo(InvitationStatus.PENDING)
    }

    @Test
    fun `an ended invitation stays as it ended, past its expiry too, and says who ended it and when`() {
        val invitation = invitation(now.plusSeconds(60))
        val by = UUID.randomUUID()

        invitation.close(InvitationStatus.REVOKED, now, by)

        assertThat(invitation.statusAt(now.plus(Duration.ofDays(30)))).isEqualTo(InvitationStatus.REVOKED)
        assertThat(invitation.isOpenAt(now)).isFalse()
        assertThat(invitation.statusChangedAt).isEqualTo(now)
        assertThat(invitation.statusChangedBy).isEqualTo(by)
    }

    @Test
    fun `a link lasts 7 days`() {
        assertThat(OrgInvitation.LIFETIME).isEqualTo(Duration.ofDays(7))
    }
}
