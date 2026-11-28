package com.synder.cruise.settings.domain

/** Platform settings outside the delivery engine (sign-in, limits, email); all are server settings ([SettingScopes.PLATFORM_KEYS]). */
object PlatformSettingKeys {
    /**
     * JSON array of a company's Google Workspace email domains (`["acme.example"]`, [com.synder.cruise.tenancy.CompanyDomains]).
     * The sign-up form makes no account for them and no mailed link sets a password; while sign-up is CLOSED they may still sign in with Google.
     */
    const val COMPANY_DOMAINS = "platform.company-domains"

    /**
     * JSON array of Google consumer domains where a verified address needs no Workspace (`hd`); seeded `["gmail.com",
     * "googlemail.com"]`. Unset or unreadable: none.
     */
    const val GOOGLE_CONSUMER_DOMAINS = "platform.google-consumer-domains"

    /**
     * JSON array of hosts a person's GitHub token may be sent to; seeded `["github.com", "api.github.com"]`. A task runs under its owner's
     * token only while every GitHub address of its project (`sources.git`) is listed, else under the organization's token
     * ([com.synder.cruise.integration.github.PersonalTokenHosts]). Empty: no personal token is sent anywhere.
     */
    const val GITHUB_TOKEN_HOSTS = "platform.github-token-hosts"

    /** Who may make an account: `CLOSED` (company domains by Google, and open invitations), `INVITE_ONLY` or `OPEN`; seeded and defaulting to CLOSED. */
    const val SIGNUP_MODE = "platform.signup-mode"

    /** The Terms page linked under "Create account": an https address, or empty to show no link. */
    const val TERMS_URL = "platform.terms-url"

    /** Markdown for the Install block of the Delivery page's guide; empty shows generic steps. */
    const val CLI_INSTALL = "platform.cli-install"

    /** The Privacy Policy page linked under "Create account": an https address, or empty to show no link. */
    const val PRIVACY_URL = "platform.privacy-url"

    /** Projects an organization may have, archived ones counted: a whole number from 1, seeded 5. */
    const val MAX_PROJECTS_PER_ORGANIZATION = "platform.max-projects-per-organization"

    /** Non-archived organizations one person may have created: a whole number from 1 to 100, seeded 3. */
    const val ORGANIZATIONS_PER_PERSON = "platform.organizations-per-person"

    /**
     * JSON object of organization keys (no secrets) to the value a new organization's row gets, seeded with neutral values.
     * Keys whose readers have no default must be in it ([com.synder.cruise.security.service.NewOrganizationTemplate]).
     */
    const val NEW_ORGANIZATION_SETTINGS = "platform.new-organization-settings"

    /**
     * JSON array of [com.synder.cruise.integration.Integration] names usable only once a platform ADMIN enables them for the
     * organization; seeded `["DATA_API"]`, empty: none.
     */
    const val RESTRICTED_INTEGRATIONS = "platform.restricted-integrations"

    /** Secret (stored encrypted) GitHub signs each App webhook delivery with (`X-Hub-Signature-256`); unset, `/api/github/webhook` takes nothing. */
    const val GITHUB_APP_WEBHOOK_SECRET = "platform.github-app.webhook-secret"

    /** The App's public `…/installations/new` address, offered in Organization settings → GitHub; unset: the page says to install it without a link. */
    const val GITHUB_APP_INSTALL_URL = "platform.github-app.install-url"

    /** Open (PENDING, not expired) invitations an organization may hold: a whole number, seeded 100; 0 stops invitations. */
    const val INVITATIONS_MAX_OPEN_PER_ORG = "platform.invitations.max-open-per-org"

    /** Invitation emails (sent or resent) and new links one organization may make per hour: seeded 50; 0 stops invitations. */
    const val INVITATIONS_SENDS_PER_HOUR_PER_ORG = "platform.invitations.sends-per-hour-per-org"

    /** Invitation emails and links to one address per day, all organizations together: seeded 5; 0 stops invitations. */
    const val INVITATIONS_SENDS_PER_DAY_PER_ADDRESS = "platform.invitations.sends-per-day-per-address"

    /** Platform-wide ceiling for invitation emails and links per hour: seeded 500; 0 stops invitations. */
    const val INVITATIONS_SENDS_PER_HOUR_OVERALL = "platform.invitations.sends-per-hour-overall"

    /** Email switch; off sends nothing except the test message. Seeded off. */
    const val EMAIL_ENABLED = "platform.email.enabled"

    /** SMTP server host name; seeded empty. */
    const val EMAIL_SMTP_HOST = "platform.email.smtp-host"

    /** SMTP server port. */
    const val EMAIL_SMTP_PORT = "platform.email.smtp-port"

    /** How the SMTP connection is secured: `STARTTLS` (required, never skipped) or `TLS` from the first byte. */
    const val EMAIL_SMTP_TLS = "platform.email.smtp-tls"

    /** SMTP user name; stored encrypted, seeded empty. */
    const val EMAIL_SMTP_USERNAME = "platform.email.smtp-username"

    /** SMTP password or provider key; stored encrypted, seeded empty. */
    const val EMAIL_SMTP_PASSWORD = "platform.email.smtp-password"

    /** Sender address of every message. */
    const val EMAIL_FROM_ADDRESS = "platform.email.from-address"

    /** Sender name of every message. */
    const val EMAIL_FROM_NAME = "platform.email.from-name"

    /** Where replies go; empty for the sender itself. */
    const val EMAIL_REPLY_TO = "platform.email.reply-to"
}
