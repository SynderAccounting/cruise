package com.synder.cruise.email

import com.synder.cruise.security.domain.EmailTokenPurpose
import com.synder.cruise.tenancy.domain.OrgInvitation
import java.time.Duration
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component

/**
 * The portal's messages, in plain text and HTML laid out by [EmailLayout]: who it is for, the one link and how long it lasts,
 * and "If you didn't ask for this, ignore this email." Nothing else — no organization's name (an invitation's aside,
 * [invitation]), no token but the one in the link, no remote image (the logo travels inside the message), nothing that
 * tracks. The links lead to the portal's own pages ([frontendUrl], `app.frontend-url`, as the Google sign-in's return does);
 * their wording and paths are the product's, not a provider's. A link carries its token in the fragment (`#token=…`), which
 * a browser never sends to a server: no access log — the UI's nginx keeps query strings — ever holds one. Every message
 * greets "Hello," and names nobody: a name is what someone typed into the sign-up form — perhaps a stranger, about somebody
 * else's address — and would put their words into a message from Cruise. Each is signed by "The Cruise team" with the
 * portal's address.
 */
@Component
class EmailMessages(
    @Value("\${app.frontend-url:http://localhost:5173}") frontendUrl: String,
) {
    private val base = frontendUrl.trimEnd('/')

    /**
     * "Confirm your email for Cruise": the link to `/verify-email` with [token], for [to] — its page confirms the address and
     * sets the password chosen there.
     */
    fun verify(
        to: String,
        token: String,
    ): EmailMessage {
        val link = "$base/verify-email#token=$token"
        return linkMessage(
            to = to,
            subject = "Confirm your email for Cruise",
            heading = "Confirm your email",
            lead = "Confirm your email address and choose a password to finish creating your Cruise account:",
            button = EmailLayout.Link("Confirm and choose a password", link),
            lifetime = EmailTokenPurpose.VERIFY_EMAIL.lifetime,
        )
    }

    /** "Reset your Cruise password": the link to `/reset-password` with [token], for [to]. */
    fun reset(
        to: String,
        token: String,
    ): EmailMessage {
        val link = "$base/reset-password#token=$token"
        return linkMessage(
            to = to,
            subject = "Reset your Cruise password",
            heading = "Reset your password",
            lead = "Set a new password for your Cruise account:",
            button = EmailLayout.Link("Set a new password", link),
            lifetime = EmailTokenPurpose.RESET_PASSWORD.lifetime,
        )
    }

    /**
     * "You already have a Cruise account": what a sign-up of an address that has an account sends, so the answer to the form is
     * the same either way. The way in and the way to a new password — no token: nothing here opens anything.
     */
    fun alreadyRegistered(to: String): EmailMessage {
        val signIn = "$base/login"
        val forgot = "$base/forgot-password"
        val lead = "Someone — perhaps you — tried to create a Cruise account with this address, and it already has one."
        return message(
            to = to,
            subject = "You already have a Cruise account",
            content =
                content(
                    heading = "You already have an account",
                    lead = listOf(lead),
                    button = EmailLayout.Link("Sign in", signIn),
                    extra = listOf(EmailLayout.Line("Forgot your password?", EmailLayout.Link("Set a new one", forgot))),
                    note = IGNORE,
                ),
        )
    }

    /**
     * "Sign in to Cruise with Google": what a sign-up of a company domain's address sends, whether it
     * has an account or not — the address is its Google Workspace's, and Cruise makes it no account by the form. The way in,
     * and no token: nothing here opens anything.
     */
    fun continueWithGoogle(to: String): EmailMessage = withGoogle(to, "Someone — perhaps you — tried to create a Cruise account with this address.")

    /**
     * "Sign in to Cruise with Google" again, for "Forgot password?" on a company domain's address, whether it has an account
     * or not: Cruise sets such an address no password, so it is sent the way in instead of a link.
     */
    fun resetWithGoogle(to: String): EmailMessage = withGoogle(to, "Someone — perhaps you — asked to reset the Cruise password of this address.")

    /** [lead], then that the address is its Google Workspace's, and the way in: the portal's sign-in page. No token. */
    private fun withGoogle(
        to: String,
        lead: String,
    ): EmailMessage {
        val signIn = "$base/login"
        val google = "Your organization's Google Workspace manages this address: sign in to Cruise with Google, using your Workspace account."
        return message(
            to = to,
            subject = "Sign in to Cruise with Google",
            content =
                content(
                    heading = "Sign in with Google",
                    lead = listOf(lead, google),
                    button = EmailLayout.Link("Sign in", signIn),
                    note = IGNORE,
                ),
        )
    }

    /** The link an invitation's [token] opens: Invitation A at `/invite`, the token in the fragment. */
    fun invitationLink(token: String): String = "$base/invite#token=$token"

    /**
     * "{Inviter} invited you to {Organization} on Cruise": who invited [to] — [inviter], their name or else their
     * address, and [inviterEmail] — into which organization, as a member or a [manager], with which [projects] (a project's
     * name and the roles it gives), and the one link, to `/invite` with [token]. Unlike the account messages it names people:
     * the inviter and the organization, whose names their manager chose and answers for — plain text, escaped in the HTML, any
     * control character made a space. No other token, no remote image, nothing that tracks.
     */
    fun invitation(
        to: String,
        token: String,
        inviter: String,
        inviterEmail: String,
        organization: String,
        manager: Boolean,
        projects: List<Pair<String, List<String>>>,
    ): EmailMessage {
        val link = invitationLink(token)
        val who = plain(inviter)
        val org = plain(organization)
        val from = if (who.equals(inviterEmail, ignoreCase = true)) who else "$who (${plain(inviterEmail)})"
        val granted =
            projects.joinToString(", ") { (name, roles) ->
                if (roles.isEmpty()) plain(name) else "${plain(name)} (${roles.joinToString(", ", transform = ::roleName)})"
            }
        val access = if (projects.isEmpty()) "" else ", with access to: $granted"
        val role = if (manager) "Manager" else "Member"
        val lead = "$from invited you to join $org in Cruise as a $role$access."
        val days = OrgInvitation.LIFETIME.toDays()
        val valid = "The invitation is for $to and is valid for $days days. If you don't know $who, ignore this email."
        val facts =
            listOf(
                "Organization" to org,
                "Access" to granted.ifEmpty { "Organization only" },
                "Role" to role,
                "Valid" to "$days days, for $to",
            )
        return message(
            to = to,
            subject = "$who invited you to $org on Cruise",
            content =
                content(
                    heading = "Join $org on Cruise",
                    lead = listOf(lead),
                    facts = facts,
                    button = EmailLayout.Link("Accept the invitation", link),
                    note = valid,
                ),
            link = link,
        )
    }

    /** The Server tab's "Send test email", to the platform admin who pressed it. */
    fun test(to: String): EmailMessage {
        val line = "This is a test message from Cruise: email sending is set up, and this server's messages reach you."
        return message(to = to, subject = "Cruise test email", content = content(heading = "Email works", lead = listOf(line)))
    }

    /**
     * "Finish signing in to Cruise with [service]": the link to `/sign-in/confirm` with [token], for [to] — an Atlassian
     * sign-in's, whose address the service does not vouch for. It works only in the browser that asked for it.
     */
    fun confirmSignIn(
        to: String,
        token: String,
        service: String,
        lifetime: Duration,
    ): EmailMessage =
        linkMessage(
            to = to,
            subject = "Finish signing in to Cruise",
            heading = "Finish signing in",
            lead = "To finish signing in to Cruise with ${plain(service)}, open this link in the browser you signed in from:",
            button = EmailLayout.Link("Finish signing in", "$base/sign-in/confirm#token=$token"),
            lifetime = lifetime,
        )

    /**
     * "[service] was added to your Cruise sign-in": what the owner of [to]'s account learns when an account of [service],
     * called [name] there, can sign in to it from now on — so a link they did not make does not go unseen. No
     * token: nothing here opens anything.
     */
    fun signInMethodAdded(
        to: String,
        service: String,
        name: String?,
    ): EmailMessage {
        val who = name?.let { "${plain(service)} account ${plain(it)}" } ?: "A ${plain(service)} account"
        val lead = "$who can now sign in to the Cruise account of this address."
        val advice = "If this wasn't you, unlink it in My Profile → Sign-in methods and tell your manager."
        return message(
            to = to,
            subject = "${plain(service)} was added to your Cruise sign-in",
            content =
                content(
                    heading = "A new way to sign in",
                    lead = listOf(lead),
                    button = EmailLayout.Link("Sign in", "$base/login"),
                    note = advice,
                ),
        )
    }

    /** A message whose [button] carries a token: the link lasts [lifetime], and the note says so. */
    private fun linkMessage(
        to: String,
        subject: String,
        heading: String,
        lead: String,
        button: EmailLayout.Link,
        lifetime: Duration,
    ): EmailMessage {
        val valid = "The link is valid for ${lifetimeText(lifetime)}."
        return message(
            to = to,
            subject = subject,
            content = content(heading = heading, lead = listOf(lead), button = button, note = "$valid $IGNORE"),
            link = button.href,
        )
    }

    /** [EmailLayout]'s content, signed with the portal's address. */
    private fun content(
        heading: String,
        lead: List<String>,
        facts: List<Pair<String, String>> = emptyList(),
        button: EmailLayout.Link? = null,
        extra: List<EmailLayout.Line> = emptyList(),
        note: String? = null,
    ) = EmailLayout.Content(heading, lead, facts, button, extra, note, portal = base)

    private fun message(
        to: String,
        subject: String,
        content: EmailLayout.Content,
        link: String? = null,
    ): EmailMessage {
        val rendered = EmailLayout.render(content)
        return EmailMessage(to = to, subject = subject, text = rendered.text, html = rendered.html, link = link)
    }

    companion object {
        private const val IGNORE = "If you didn't ask for this, ignore this email."

        /** "24 hours", "1 hour", "30 minutes": how long a link lasts, as the message says it. */
        fun lifetimeText(lifetime: Duration): String {
            val hours = lifetime.toHours()
            if (hours > 0 && lifetime == Duration.ofHours(hours)) return if (hours == 1L) "1 hour" else "$hours hours"
            val minutes = lifetime.toMinutes()
            return if (minutes == 1L) "1 minute" else "$minutes minutes"
        }

        /** [text] on one line: every run of control characters — line breaks among them — one space, the ends trimmed. */
        private fun plain(text: String): String = text.replace(CONTROL, " ").trim()

        private val CONTROL = Regex("\\p{Cc}+")

        /** A project role as the invitation says it: Project Manager, Lead, Developer, QA. */
        private fun roleName(role: String): String =
            if (role.length <= 2) role else role.lowercase().split('_').joinToString(" ") { it.replaceFirstChar(Char::uppercase) }
    }
}
