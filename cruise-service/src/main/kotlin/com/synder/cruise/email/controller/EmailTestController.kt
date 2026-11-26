package com.synder.cruise.email.controller

import com.synder.cruise.audit.Audited
import com.synder.cruise.email.EmailDelivery
import com.synder.cruise.email.EmailMessages
import com.synder.cruise.email.EmailSettings
import com.synder.cruise.email.dto.EmailTestResult
import jakarta.mail.AuthenticationFailedException
import mu.KotlinLogging
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.core.userdetails.UserDetails
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

private val logger = KotlinLogging.logger {}

/**
 * The Server tab's "Send test email": one message to the signed-in platform admin's own address, sent at once
 * through the settings as they are — whether sending is switched on or not, so the credentials can be checked first. A
 * platform admin's alone (`SecurityConfiguration`, and here), whatever their organization: the request runs as nobody.
 */
@RestController
@RequestMapping("/api/admin/email")
@PreAuthorize("hasRole('ADMIN')")
class EmailTestController(
    private val settings: EmailSettings,
    private val delivery: EmailDelivery,
    private val messages: EmailMessages,
) {
    @PostMapping("/test")
    @Audited(action = "send-test-email", module = "platform")
    fun sendTest(
        @AuthenticationPrincipal user: UserDetails,
    ): EmailTestResult {
        val config = settings.current()
        config.missing()?.let { return EmailTestResult(ok = false, error = it) }
        return try {
            EmailTestResult(ok = true, response = delivery.sendNow(messages.test(user.username), config))
        } catch (e: Exception) {
            logger.warn { "Test email to ${user.username} not sent: ${e.message}" }
            failure(e)
        }
    }

    companion object {
        private const val MAX_ERROR = 300

        /** What to check when the server refused the credentials — the same for every provider: they are the settings'. */
        const val CREDENTIALS_HINT = "The SMTP server refused the user name and password: check both on this tab."

        /** [e] as the result of a test that failed: its first line, and — for refused credentials — what to check. */
        fun failure(e: Exception): EmailTestResult {
            val causes = generateSequence<Throwable>(e) { it.cause }.toList()
            val error =
                causes
                    .firstNotNullOfOrNull {
                        it.message
                            ?.lineSequence()
                            ?.firstOrNull()
                            ?.trim()
                            ?.takeIf(String::isNotEmpty)
                    }?.take(MAX_ERROR)
                    ?: e.javaClass.simpleName
            // 535 is SMTP's "authentication failed", whichever layer of the failure carries it.
            val refused = causes.any { it is AuthenticationFailedException || it.message?.trimStart()?.startsWith("535") == true }
            return EmailTestResult(ok = false, error = error, hint = if (refused) CREDENTIALS_HINT else null)
        }
    }
}
