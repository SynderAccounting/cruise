package com.synder.cruise.delivery.process

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.config.SessionSandboxSetting
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.settings.service.SettingsService
import mu.KotlinLogging
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.event.EventListener
import org.springframework.core.annotation.Order
import org.springframework.stereotype.Component

private val logger = KotlinLogging.logger {}

/**
 * A new installation starts with the session sandbox on wherever it can run.
 *
 * The switch is seeded off ([DeliverySettingKeys.SESSION_SANDBOX]), and on is fail-closed: where bubblewrap cannot run, every
 * agent run is refused. So seeding it on would break every installation without the Docker options the sandbox needs. Instead,
 * at the start of an installation nobody has signed up to yet — no account at all — once the self-check found the sandbox able
 * to run and every deep check passed ([SandboxProbe]), the switch is turned on, and the log says so. Where it cannot run the
 * log says why it stays off. An installation in use is never touched: its switch is an administrator's decision. The first
 * organization made afterwards finds the sandbox on, so its agent sessions run confined from the start.
 */
@Component
class NewInstallationSandbox(
    private val users: UserRepository,
    private val settings: DeliverySettingsResolver,
    private val settingsService: SettingsService,
    private val selfCheck: SandboxSelfCheck,
    private val probe: SandboxProbe,
    /** Off in the tests' profile: a test context starts on a database with no account, wherever the tests run. */
    @Value("\${cruise.new-installation-sandbox:true}") private val enabled: Boolean = true,
) {
    /** After the deep check ([SandboxProbe], order 40), before the setup page's code is written. */
    @Order(STARTUP_ORDER)
    @EventListener(ApplicationReadyEvent::class)
    fun onStartup() {
        try {
            decide()
        } catch (e: Exception) {
            logger.warn { "Session sandbox: whether to switch it on for a new installation could not be decided: ${e.message}" }
        }
    }

    /** Switches the sandbox on for a new installation where it can run; answers whether it did. */
    fun decide(): Boolean {
        if (!enabled || users.count() > 0) return false
        if (SessionSandboxSetting.isOn(settings)) return false
        val status = selfCheck.status()
        val report = probe.last()
        val failed = report?.checks.orEmpty().filterNot { it.passed }
        val why =
            when {
                !status.available -> status.reason ?: "it cannot run here"
                report == null -> "its deep check did not run"
                failed.isNotEmpty() -> "${failed.size} of its checks failed (${failed.joinToString("; ") { it.name }})"
                else -> null
            }
        if (why != null) {
            logger.warn {
                "Session sandbox: stays off for this new installation — $why. Agent sessions of an organization with local " +
                    "sessions run unconfined until it is on; docker/session-sandbox.md says what it needs."
            }
            return false
        }
        val switched =
            settingsService.putPlatformByPortal(DeliverySettingKeys.SESSION_SANDBOX, SessionSandboxSetting.ON) { current ->
                current == null || !current.trim().equals(SessionSandboxSetting.ON, ignoreCase = true)
            }
        if (switched) {
            logger.info {
                "Session sandbox: switched on for this new installation — it can run here and every check passed " +
                    "(Platform settings → Execution & paths switches it off)"
            }
        }
        return switched
    }

    private companion object {
        const val STARTUP_ORDER = 45
    }
}
