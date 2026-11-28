package com.synder.cruise.delivery.process

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.settings.service.SettingsService
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyString
import org.mockito.ArgumentMatchers.eq
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`

/**
 * A new installation starts with the session sandbox on where it can run — and only a new one, and only there: on is
 * fail-closed, and an installation in use keeps its administrator's choice.
 */
class NewInstallationSandboxTest {
    private val users = mock(UserRepository::class.java)
    private val settings = mock(DeliverySettingsResolver::class.java)
    private val settingsService = mock(SettingsService::class.java)
    private val selfCheck = mock(SandboxSelfCheck::class.java)
    private val probe = mock(SandboxProbe::class.java)
    private val switch = NewInstallationSandbox(users, settings, settingsService, selfCheck, probe)

    private fun key(): String = eq(DeliverySettingKeys.SESSION_SANDBOX) ?: DeliverySettingKeys.SESSION_SANDBOX

    private fun on(): String = eq("on") ?: "on"

    private fun text(): String = anyString() ?: ""

    private fun holds(): (String?) -> Boolean = any() ?: { _: String? -> true }

    private fun installation(
        accounts: Long = 0,
        switchedOn: Boolean = false,
        available: Boolean = true,
        checks: List<Boolean>? = listOf(true, true),
    ) {
        `when`(users.count()).thenReturn(accounts)
        `when`(settings.getString(key(), text())).thenReturn(if (switchedOn) "on" else "off")
        `when`(selfCheck.status()).thenReturn(SandboxStatus(available = available, reason = if (available) null else "bwrap: no namespaces"))
        `when`(probe.last()).thenReturn(
            checks?.let { list ->
                SandboxProbeReport(list.mapIndexed { i, ok -> SandboxCheck("check $i", ok, null) }, "/opt/repos")
            },
        )
        `when`(settingsService.putPlatformByPortal(key(), on(), holds())).thenReturn(true)
    }

    @Test
    fun `a new installation where every check passed switches the sandbox on`() {
        installation()

        assertThat(switch.decide()).isTrue()
        verify(settingsService).putPlatformByPortal(key(), on(), holds())
    }

    @Test
    fun `an installation with an account keeps its switch as it is`() {
        installation(accounts = 1)

        assertThat(switch.decide()).isFalse()
        verify(settingsService, never()).putPlatformByPortal(text(), text(), holds())
    }

    @Test
    fun `where the sandbox cannot run, or a check failed, or none ran, it stays off`() {
        for (case in listOf(
            { installation(available = false) },
            { installation(checks = listOf(true, false)) },
            { installation(checks = null) },
        )) {
            case()
            assertThat(switch.decide()).isFalse()
        }
        verify(settingsService, never()).putPlatformByPortal(text(), text(), holds())
    }
}
