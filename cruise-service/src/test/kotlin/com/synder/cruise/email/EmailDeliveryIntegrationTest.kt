package com.synder.cruise.email

import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.settings.domain.PlatformSettingKeys
import java.time.Duration
import javax.sql.DataSource
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.ApplicationContext
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.ActiveProfiles
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate

/**
 * The portal's messages in a running context: tests reach the capture, never SMTP; a message goes out on a
 * sending thread once sending is on and set up, after its transaction commits — never when it rolls back, nor while off.
 */
@SpringBootTest(properties = ["spring.quartz.auto-startup=false"])
@ActiveProfiles("test")
@Tag("integration")
class EmailDeliveryIntegrationTest {
    @Autowired lateinit var delivery: EmailDelivery

    @Autowired lateinit var capture: CapturingEmailSender

    @Autowired lateinit var context: ApplicationContext

    @Autowired lateinit var settings: DeliverySettingsResolver

    @Autowired lateinit var transactions: PlatformTransactionManager

    @Autowired lateinit var dataSource: DataSource

    private val jdbc by lazy { JdbcTemplate(dataSource) }

    private val to = "email-delivery@acme.example"

    private val message = EmailMessage(to = to, subject = "Confirm your email for Cruise", text = "text", html = "<p>html</p>")

    @AfterEach
    fun tearDown() {
        setPlatformValue(PlatformSettingKeys.EMAIL_ENABLED, "false")
        setPlatformValue(PlatformSettingKeys.EMAIL_SMTP_HOST, "")
        capture.forget(to)
    }

    private fun sendingOn() {
        setPlatformValue(PlatformSettingKeys.EMAIL_ENABLED, "true")
        setPlatformValue(PlatformSettingKeys.EMAIL_SMTP_HOST, "smtp.example.com")
    }

    @Test
    fun `tests send through the capture, and the SMTP sender is there beside it`() {
        assertThat(context.getBean(EmailSender::class.java)).isSameAs(capture)
        assertThat(context.getBeansOfType(EmailSender::class.java).values.map { it.javaClass.simpleName })
            .contains("SmtpEmailSender", "CapturingEmailSender")
    }

    @Test
    fun `with sending on, a message goes out on a sending thread through the settings of the moment`() {
        sendingOn()

        delivery.send(message)

        val sent = capture.awaitSentTo(to).single()
        assertThat(sent.message).isEqualTo(message)
        assertThat(sent.config.host).isEqualTo("smtp.example.com")
        assertThat(sent.config.fromAddress).isEqualTo(platformValue(PlatformSettingKeys.EMAIL_FROM_ADDRESS)).contains("@")
    }

    @Test
    fun `a message of a transaction that rolls back never goes out, and none goes out while sending is off`() {
        sendingOn()
        TransactionTemplate(transactions).executeWithoutResult { status ->
            delivery.send(message)
            status.setRollbackOnly()
        }
        setPlatformValue(PlatformSettingKeys.EMAIL_ENABLED, "false")
        delivery.send(message)

        assertThat(capture.awaitSentTo(to, within = Duration.ofMillis(500))).isEmpty()
    }

    /** The platform row of [key] set as an administrator's save would leave it, the cached value forgotten. */
    private fun platformValue(key: String): String? =
        jdbc.queryForObject("SELECT value FROM settings WHERE key = ? AND org_id IS NULL AND project_id IS NULL", String::class.java, key)

    private fun setPlatformValue(
        key: String,
        value: String,
    ) {
        jdbc.update("UPDATE settings SET value = ? WHERE key = ? AND org_id IS NULL AND project_id IS NULL", value, key)
        settings.evict()
    }
}
