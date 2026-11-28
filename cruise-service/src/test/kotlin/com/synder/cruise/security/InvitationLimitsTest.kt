package com.synder.cruise.security

import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.settings.domain.PlatformSettingKeys
import com.synder.cruise.shared.exception.TooManyRequestsException
import java.time.Duration
import java.time.Instant
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.assertj.core.api.Assertions.catchThrowableOfType
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

/**
 * The invitation limits: the four Server-tab numbers read on every call, windows on a clock of the test's own, a
 * limiter rebuilt when its number changes, 0 stopping invitations, and what a save of one of the keys may store.
 */
class InvitationLimitsTest {
    private val resolver: DeliverySettingsResolver = mock(DeliverySettingsResolver::class.java)
    private var clock = Instant.parse("2026-10-28T10:00:00Z")
    private val limits = InvitationLimits(resolver) { clock }
    private val acme = UUID.randomUUID()
    private val globex = UUID.randomUUID()

    private fun stored(
        key: String,
        value: Int,
    ) {
        `when`(resolver.getInt(key, InvitationLimits.DEFAULTS.getValue(key))).thenReturn(value)
    }

    @BeforeEach
    fun seeded() {
        InvitationLimits.DEFAULTS.forEach { (key, value) -> stored(key, value) }
        `when`(resolver.getString(PlatformSettingKeys.GOOGLE_CONSUMER_DOMAINS, "")).thenReturn("""["gmail.com","googlemail.com"]""")
    }

    @Test
    fun `an organization sends its hourly number, then waits for the window to end`() {
        stored(PlatformSettingKeys.INVITATIONS_SENDS_PER_HOUR_PER_ORG, 2)

        limits.send(acme, "a@example.com")
        limits.send(acme, "b@example.com")
        val refused = catchThrowableOfType(TooManyRequestsException::class.java) { limits.send(acme, "c@example.com") }

        assertThat(refused.retryAfter).isEqualTo(Duration.ofHours(1))
        limits.send(globex, "c@example.com")
        clock = clock.plus(Duration.ofHours(1))
        limits.send(acme, "c@example.com")
    }

    @Test
    fun `one address gets its daily number from all organizations together`() {
        stored(PlatformSettingKeys.INVITATIONS_SENDS_PER_DAY_PER_ADDRESS, 2)

        limits.send(acme, "Jordan@Example.com ")
        limits.send(globex, "jordan@example.com")

        assertThatThrownBy { limits.send(UUID.randomUUID(), "JORDAN@example.com") }.isInstanceOf(TooManyRequestsException::class.java)
        limits.send(acme, "sam@example.com")
        clock = clock.plus(Duration.ofDays(1))
        limits.send(acme, "jordan@example.com")
    }

    @Test
    fun `one mailbox is one address - a plus tag dropped everywhere, dots too on Google's consumer domains`() {
        assertThat(limits.addressKey(" Jordan+Work@Example.com ")).isEqualTo("jordan@example.com")
        assertThat(limits.addressKey("j.ordan@example.com")).isEqualTo("j.ordan@example.com")
        assertThat(limits.addressKey("J.Or.Dan+1@Gmail.com")).isEqualTo("jordan@gmail.com")
        assertThat(limits.addressKey("j.ordan+x+y@googlemail.com")).isEqualTo("jordan@googlemail.com")
        assertThat(limits.addressKey("+tag@example.com")).isEqualTo("+tag@example.com")
        assertThat(limits.addressKey("not-an-address")).isEqualTo("not-an-address")

        `when`(resolver.getString(PlatformSettingKeys.GOOGLE_CONSUMER_DOMAINS, "")).thenReturn("")
        assertThat(limits.addressKey("j.ordan+1@gmail.com")).describedAs("no consumer domain set").isEqualTo("j.ordan@gmail.com")
    }

    @Test
    fun `spellings of one mailbox share its daily number`() {
        stored(PlatformSettingKeys.INVITATIONS_SENDS_PER_DAY_PER_ADDRESS, 2)

        limits.send(acme, "jordan+1@gmail.com")
        limits.send(globex, "j.o.r.d.a.n@gmail.com")

        assertThatThrownBy { limits.send(UUID.randomUUID(), "Jordan+2@Gmail.com") }.isInstanceOf(TooManyRequestsException::class.java)
        limits.send(acme, "j.ordan@example.com")
    }

    @Test
    fun `the platform's hourly ceiling holds all organizations together`() {
        stored(PlatformSettingKeys.INVITATIONS_SENDS_PER_HOUR_OVERALL, 3)

        repeat(3) { limits.send(UUID.randomUUID(), "person-$it@example.com") }

        assertThatThrownBy { limits.send(UUID.randomUUID(), "another@example.com") }.isInstanceOf(TooManyRequestsException::class.java)
    }

    @Test
    fun `a changed number rebuilds its limiter, whose counts start again`() {
        stored(PlatformSettingKeys.INVITATIONS_SENDS_PER_HOUR_PER_ORG, 1)
        limits.send(acme, "a@example.com")
        assertThatThrownBy { limits.send(acme, "b@example.com") }.isInstanceOf(TooManyRequestsException::class.java)

        stored(PlatformSettingKeys.INVITATIONS_SENDS_PER_HOUR_PER_ORG, 2)

        limits.send(acme, "b@example.com")
        limits.send(acme, "c@example.com")
        assertThatThrownBy { limits.send(acme, "d@example.com") }.isInstanceOf(TooManyRequestsException::class.java)
    }

    @Test
    fun `0 stops every send, whichever of the three it is`() {
        val sendLimits =
            listOf(
                PlatformSettingKeys.INVITATIONS_SENDS_PER_HOUR_PER_ORG,
                PlatformSettingKeys.INVITATIONS_SENDS_PER_DAY_PER_ADDRESS,
                PlatformSettingKeys.INVITATIONS_SENDS_PER_HOUR_OVERALL,
            )
        for (key in sendLimits) {
            seeded()
            stored(key, 0)

            assertThatThrownBy { limits.send(UUID.randomUUID(), "${UUID.randomUUID()}@example.com") }
                .describedAs(key)
                .isInstanceOf(TooManyRequestsException::class.java)
        }
    }

    @Test
    fun `the open cap reads its number, 0 included, and a negative one as the default`() {
        stored(PlatformSettingKeys.INVITATIONS_MAX_OPEN_PER_ORG, 0)
        assertThat(limits.maxOpen()).isZero()
        stored(PlatformSettingKeys.INVITATIONS_MAX_OPEN_PER_ORG, 7)
        assertThat(limits.maxOpen()).isEqualTo(7)
        stored(PlatformSettingKeys.INVITATIONS_MAX_OPEN_PER_ORG, -1)
        assertThat(limits.maxOpen()).isEqualTo(100)
    }

    @Test
    fun `a save of one of the keys stores a whole number from 0, or empty`() {
        val key = PlatformSettingKeys.INVITATIONS_SENDS_PER_DAY_PER_ADDRESS
        assertThat(limits.validate(key, " 12 ")).isEqualTo("12")
        assertThat(limits.validate(key, "0")).isEqualTo("0")
        assertThat(limits.validate(key, "")).isEmpty()
        for (value in listOf("-1", "five", "2.5")) {
            assertThatThrownBy { limits.validate(key, value) }
                .describedAs(value)
                .isInstanceOf(IllegalArgumentException::class.java)
                .hasMessageContaining("whole number from 0")
        }
        assertThat(limits.validate("platform.other", "anything")).isEqualTo("anything")
    }
}
