package com.synder.cruise.email

import java.time.Duration
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.web.util.HtmlUtils

/** The portal's messages: who it is for, the one link and how long it lasts, and nothing else. */
class EmailMessagesTest {
    private val messages = EmailMessages("https://cruise.example/")
    private val token = "Ab_3".repeat(10) + "xyz"
    private val portal = "https://cruise.example"
    private val signature = "The Cruise team\n$portal"
    private val footer = "This is an automatic message about your Cruise account at $portal."
    private val ignore = "If you didn't ask for this, ignore this email."

    /** Every message the portal sends, once. */
    private fun all(): List<EmailMessage> =
        listOf(
            messages.verify("x@example.com", token),
            messages.reset("x@example.com", token),
            messages.alreadyRegistered("x@example.com"),
            messages.continueWithGoogle("x@example.com"),
            messages.resetWithGoogle("x@example.com"),
            messages.invitation(
                to = "x@example.com",
                token = token,
                inviter = "Alex Morgan",
                inviterEmail = "alex@acme.example",
                organization = "Acme Ltd",
                manager = false,
                projects = listOf("Web" to listOf("QA")),
            ),
            messages.test("x@example.com"),
            messages.confirmSignIn("x@example.com", token, "Atlassian", Duration.ofMinutes(30)),
            messages.signInMethodAdded("x@example.com", "GitHub", "ada"),
        )

    /** The hrefs of [html]'s anchors, in order, unescaped. */
    private fun hrefs(html: String): List<String> =
        Regex("<a href=\"([^\"]*)\"")
            .findAll(html)
            .map { HtmlUtils.htmlUnescape(it.groupValues[1]) }
            .toList()

    /** The button's link and label, unescaped; null when the message has no button. */
    private fun button(html: String): Pair<String, String>? =
        Regex("<a href=\"([^\"]*)\" style=\"display:inline-block[^\"]*\">([^<]*)</a>")
            .find(html)
            ?.let { HtmlUtils.htmlUnescape(it.groupValues[1]) to HtmlUtils.htmlUnescape(it.groupValues[2]) }

    /** The text of [html]'s first paragraph. */
    private fun firstParagraph(html: String): String = Regex("<p [^>]*>(.*?)</p>").find(html)!!.groupValues[1]

    @Test
    fun `the confirmation greets Hello, with the one link to the verify page and its day`() {
        val message = messages.verify("jordan@example.com", token)
        val link = "https://cruise.example/verify-email#token=$token"

        assertThat(message.to).isEqualTo("jordan@example.com")
        assertThat(message.subject).isEqualTo("Confirm your email for Cruise")
        assertThat(message.link).isEqualTo(link)
        assertThat(message.text.split("\n\n"))
            .containsExactly(
                "Hello,",
                "Confirm your email address and choose a password to finish creating your Cruise account:",
                link,
                "The link is valid for 24 hours. $ignore",
                signature,
                footer,
            )
        assertThat(button(message.html)).isEqualTo(link to "Confirm and choose a password")
        assertThat(message.html).contains(">Confirm your email</h1>").contains("Or open this link: <a href=\"$link\"")
    }

    @Test
    fun `the reset is the one link to the reset page and its hour`() {
        val message = messages.reset("kate@acme.example", token)

        assertThat(message.subject).isEqualTo("Reset your Cruise password")
        assertThat(message.link).isEqualTo("https://cruise.example/reset-password#token=$token")
        assertThat(message.text).startsWith("Hello,").contains("The link is valid for 1 hour.")
        assertThat(button(message.html)).isEqualTo(message.link to "Set a new password")
        assertThat(message.html).contains(">Reset your password</h1>")
    }

    @Test
    fun `an address that has an account is told how to sign in or reset - and given no token`() {
        val message = messages.alreadyRegistered("kate@acme.example")

        assertThat(message.subject).isEqualTo("You already have a Cruise account")
        assertThat(message.link).isNull()
        assertThat(message.text.split("\n\n"))
            .containsExactly(
                "Hello,",
                "Someone — perhaps you — tried to create a Cruise account with this address, and it already has one.",
                "Sign in: https://cruise.example/login",
                "Forgot your password? Set a new one: https://cruise.example/forgot-password",
                ignore,
                signature,
                footer,
            )
        assertThat(message.text).doesNotContain("token")
        assertThat(button(message.html)).isEqualTo("https://cruise.example/login" to "Sign in")
        assertThat(message.html)
            .contains(">You already have an account</h1>")
            .contains("Forgot your password? <a href=\"https://cruise.example/forgot-password\" style=\"color:#0b0c0e;\">Set a new one</a>.")
    }

    @Test
    fun `a company address is sent to Google, with the one way in`() {
        val message = messages.continueWithGoogle("kate@acme.example")

        assertThat(message.link).isNull()
        assertThat(message.text).contains("Workspace").contains("Sign in: https://cruise.example/login").contains(ignore)
        assertThat(button(message.html)).isEqualTo("https://cruise.example/login" to "Sign in")
        assertThat(message.html).contains(">Sign in with Google</h1>")
    }

    @Test
    fun `a company address asking for a new password is sent to Google too, with no link`() {
        val message = messages.resetWithGoogle("kate@acme.example")

        assertThat(message.subject).isEqualTo("Sign in to Cruise with Google")
        assertThat(message.link).isNull()
        assertThat(message.text)
            .contains("asked to reset the Cruise password of this address")
            .contains("Workspace")
            .contains("Sign in: https://cruise.example/login")
        assertThat(button(message.html)).isEqualTo("https://cruise.example/login" to "Sign in")
    }

    @Test
    fun `a finished sign-in waits on its link, a new way to sign in is told, and each has its button`() {
        val confirm = messages.confirmSignIn("ada@acme.example", token, "Atlassian", Duration.ofMinutes(30))
        val added = messages.signInMethodAdded("ada@acme.example", "GitHub", "ada<script>")

        assertThat(confirm.link).isEqualTo("https://cruise.example/sign-in/confirm#token=$token")
        assertThat(confirm.text).contains("valid for 30 minutes. $ignore")
        assertThat(button(confirm.html)).isEqualTo(confirm.link to "Finish signing in")
        assertThat(added.link).isNull()
        assertThat(added.text).contains("GitHub account ada<script> can now sign in").contains("If this wasn't you, unlink it")
        assertThat(button(added.html)).isEqualTo("https://cruise.example/login" to "Sign in")
        assertThat(added.html).contains("ada&lt;script&gt;").doesNotContain("<script").contains(">A new way to sign in</h1>")
    }

    /**
     * A name is what someone typed into the sign-up form — perhaps a stranger, about somebody else's address — so
     * no message carries one: each greets "Hello,", whoever it is for.
     */
    @Test
    fun `every message greets Hello, and names nobody`() {
        for (message in all()) {
            assertThat(message.text.lines().first()).describedAs(message.subject).isEqualTo("Hello,")
            assertThat(firstParagraph(message.html)).describedAs(message.subject).isEqualTo("Hello,")
        }
    }

    /** No image but the logo, which travels inside the message: nothing is fetched, nothing tracks. */
    @Test
    fun `every message shows the logo from inside the message and fetches no image`() {
        for (message in all()) {
            val images = Regex("<img [^>]*>").findAll(message.html).map { it.value }.toList()
            assertThat(images).describedAs(message.subject).hasSize(1)
            assertThat(images.single())
                .contains("src=\"cid:cruise-logo\"")
                .contains("width=\"32\"")
                .contains("height=\"32\"")
                .contains("alt=\"Cruise\"")
                .contains("display:block")
            assertThat(message.html).describedAs(message.subject).doesNotContain("src=\"http").doesNotContain("url(")
        }
    }

    @Test
    fun `every message is signed by the Cruise team with the portal's address, above the footer`() {
        for (message in all()) {
            assertThat(message.text).describedAs(message.subject).endsWith("\n\n$signature\n\n$footer").doesNotContain("— Cruise")
            assertThat(message.html)
                .describedAs(message.subject)
                .contains("<b style=\"color:#0b0c0e;\">The Cruise team</b><br><a href=\"$portal\"")
                .contains(">$footer</td>")
                .doesNotContain("— Cruise")
        }
    }

    @Test
    fun `a message's link is its button's, and its text carries it`() {
        for (message in all().filter { it.link != null }) {
            assertThat(button(message.html)?.first).describedAs(message.subject).isEqualTo(message.link)
            assertThat(message.text).describedAs(message.subject).contains(message.link)
        }
    }

    @Test
    fun `the messages that always said to ignore them still do`() {
        val told = all().filter { ignore in it.text }.map { it.subject }

        assertThat(told).containsExactly(
            "Confirm your email for Cruise",
            "Reset your Cruise password",
            "You already have a Cruise account",
            "Sign in to Cruise with Google",
            "Sign in to Cruise with Google",
            "Finish signing in to Cruise",
        )
        for (message in all().filter { it.subject in told }) {
            assertThat(message.html).describedAs(message.subject).contains("If you didn&#39;t ask for this, ignore this email.")
        }
    }

    /** Every element closed, no placeholder left, nothing missing. */
    @Test
    fun `every message renders whole`() {
        for (message in all()) {
            val html = message.html
            assertThat(html).describedAs(message.subject).startsWith("<!DOCTYPE html>\n").endsWith("</html>\n")
            for (tag in listOf("html", "head", "body", "table", "tr", "td", "h1", "p", "a", "b")) {
                val opened = Regex("<$tag[ >]").findAll(html).count()
                assertThat(opened).describedAs("${message.subject}: <$tag>").isPositive().isEqualTo(Regex("</$tag>").findAll(html).count())
            }
            assertThat(html).describedAs(message.subject).contains("<meta name=\"color-scheme\" content=\"light\">")
            for (body in listOf(message.subject, message.text, html)) {
                assertThat(body)
                    .describedAs(message.subject)
                    .doesNotContain("{{")
                    .doesNotContain("}}")
                    .doesNotContain("null")
            }
        }
    }

    @Test
    fun `a lifetime reads in hours or minutes`() {
        assertThat(EmailMessages.lifetimeText(Duration.ofHours(24))).isEqualTo("24 hours")
        assertThat(EmailMessages.lifetimeText(Duration.ofHours(1))).isEqualTo("1 hour")
        assertThat(EmailMessages.lifetimeText(Duration.ofMinutes(30))).isEqualTo("30 minutes")
    }

    @Test
    fun `the test message has no link`() {
        val message = messages.test("admin@acme.example")

        assertThat(message.subject).isEqualTo("Cruise test email")
        assertThat(message.link).isNull()
        assertThat(message.text).contains("email sending is set up")
        assertThat(button(message.html)).isNull()
        assertThat(message.html).contains(">Email works</h1>").doesNotContain("Or open this link")
    }

    @Test
    fun `an invitation names its inviter and organization, the role and projects, with the one link to the invite page`() {
        val message =
            messages.invitation(
                to = "jordan@example.com",
                token = token,
                inviter = "Alex Morgan",
                inviterEmail = "alex@acme.example",
                organization = "Acme Ltd",
                manager = false,
                projects = listOf("Backend" to listOf("DEVELOPER", "QA"), "B-Importer" to listOf("LEAD", "PROJECT_MANAGER"), "Docs" to emptyList()),
            )
        val link = "https://cruise.example/invite#token=$token"

        assertThat(message.to).isEqualTo("jordan@example.com")
        assertThat(message.subject).isEqualTo("Alex Morgan invited you to Acme Ltd on Cruise")
        assertThat(message.link).isEqualTo(link)
        assertThat(message.text.split("\n\n"))
            .containsExactly(
                "Hello,",
                "Alex Morgan (alex@acme.example) invited you to join Acme Ltd in Cruise as a Member, with access to: " +
                    "Backend (Developer, QA), B-Importer (Lead, Project Manager), Docs.",
                "Organization: Acme Ltd\n" +
                    "Access: Backend (Developer, QA), B-Importer (Lead, Project Manager), Docs\n" +
                    "Role: Member\n" +
                    "Valid: 7 days, for jordan@example.com",
                "Accept the invitation: $link",
                "The invitation is for jordan@example.com and is valid for 7 days. If you don't know Alex Morgan, ignore this email.",
                signature,
                footer,
            )
        assertThat(button(message.html)).isEqualTo(link to "Accept the invitation")
        assertThat(message.html)
            .contains(">Join Acme Ltd on Cruise</h1>")
            .contains("<b style=\"color:#0b0c0e;\">Organization:</b> Acme Ltd<br>")
            .contains("<b style=\"color:#0b0c0e;\">Valid:</b> 7 days, for jordan@example.com</p>")
    }

    /** One link with the token, in its fragment and nowhere else; names as plain text, escaped, on one line. */
    @Test
    fun `an invitation carries its token once, in the fragment, and its names as plain escaped text`() {
        val message =
            messages.invitation(
                to = "sam@example.com",
                token = token,
                inviter = "Eve <b>\r\nBcc: x@evil.example",
                inviterEmail = "eve@acme.example",
                organization = "Your password <a href=\"#reset\">expired</a>",
                manager = true,
                projects = emptyList(),
            )
        val link = "https://cruise.example/invite#token=$token"

        assertThat(message.subject).doesNotContain("\n").doesNotContain("\r").startsWith("Eve <b> Bcc: x@evil.example invited you")
        assertThat(message.text)
            .contains("as a Manager.")
            .doesNotContain("with access to")
            .contains("Access: Organization only\nRole: Manager")
        assertThat(message.text.split(token)).describedAs("the token, once").hasSize(2)
        val links = Regex("https?://\\S+").findAll(message.text).map { it.value.trimEnd('.') }.toSet()
        assertThat(links).describedAs("the invitation's link and the portal's address").containsExactlyInAnyOrder(link, portal)
        assertThat(message.html.split(token)).describedAs("the token in the button and in the raw link's address and label").hasSize(4)
        assertThat(hrefs(message.html)).describedAs("the button, the raw link, the signature").containsExactly(link, link, portal)
        for (body in listOf(message.text, message.html)) assertThat(body).doesNotContain("?token=").doesNotContain("/invite/")
        assertThat(message.html)
            .contains("&lt;a href=&quot;#reset&quot;&gt;")
            .contains("Eve &lt;b&gt;")
            .doesNotContain("<a href=\"#reset\"")
            .doesNotContain("Eve <b>")
    }
}
