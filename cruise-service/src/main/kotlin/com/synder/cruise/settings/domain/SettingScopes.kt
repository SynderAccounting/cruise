package com.synder.cruise.settings.domain

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.sources.SourceSettingKeys

/** Which level a setting key belongs to; the lookup reads the most specific row there is ([com.synder.cruise.settings.service.SettingsLookup]). */
object SettingScopes {
    /** Server settings (paths, binaries, timeouts, cadence, session cap); only a platform ADMIN changes them. */
    val PLATFORM_KEYS: Set<String> =
        setOf(
            DeliverySettingKeys.REPOS_BASE_PATH,
            DeliverySettingKeys.CLAUDE_BINARY,
            DeliverySettingKeys.CODEX_BINARY,
            DeliverySettingKeys.GEMINI_BINARY,
            DeliverySettingKeys.CLAUDE_MODELS,
            DeliverySettingKeys.CODEX_MODELS,
            DeliverySettingKeys.GEMINI_MODELS,
            DeliverySettingKeys.MAX_CONCURRENT_SESSIONS,
            DeliverySettingKeys.SESSION_SANDBOX,
            DeliverySettingKeys.GIT_TIMEOUT_MINUTES,
            DeliverySettingKeys.HTTP_CONNECT_TIMEOUT_SECONDS,
            DeliverySettingKeys.HTTP_READ_TIMEOUT_SECONDS,
            DeliverySettingKeys.CHAT_TURN_TIMEOUT_MINUTES,
            DeliverySettingKeys.CHAT_TURNS_PER_ORGANIZATION,
            DeliverySettingKeys.QUEUE_POLL_INTERVAL_MS,
            DeliverySettingKeys.REVIEW_CHECK_INTERVAL_MS,
            DeliverySettingKeys.JIRA_SYNC_INTERVAL_MS,
            DeliverySettingKeys.REPO_REFRESH_INTERVAL_MS,
            DeliverySettingKeys.PHASE_WATCHDOG_ENABLED,
            DeliverySettingKeys.PHASE_IDLE_TIMEOUT_MS,
            DeliverySettingKeys.PHASE_WATCHDOG_INTERVAL_MS,
            DeliverySettingKeys.PHASE_WATCHDOG_MAX_RESTARTS,
            DeliverySettingKeys.SESSION_MAX_MINUTES,
            DeliverySettingKeys.PHASE_START_MAX_PREPARE_MINUTES,
            DeliverySettingKeys.RECONCILE_MAX_RESUMES,
            DeliverySettingKeys.AGENT_GRADLE_JVM_ARGS,
            DeliverySettingKeys.AGENT_GRADLE_FORK_MAX_HEAP,
            DeliverySettingKeys.AGENT_CODENARC_HEAP,
            DeliverySettingKeys.NODE_MODULES_WARMUP_WAIT_SECONDS,
            DeliverySettingKeys.CLAUDE_CREDIT_EXHAUSTED_PATTERNS,
            DeliverySettingKeys.CLAUDE_INVALID_KEY_PATTERNS,
            DeliverySettingKeys.CLAUDE_RATE_LIMIT_PATTERNS,
            DeliverySettingKeys.CLAUDE_INVALID_TOKEN_PATTERNS,
            DeliverySettingKeys.CLAUDE_PAUSE_RETRY_MINUTES,
            DeliverySettingKeys.GEMINI_QUOTA_PATTERNS,
            SourceSettingKeys.COLLECTOR,
            PlatformSettingKeys.COMPANY_DOMAINS,
            PlatformSettingKeys.GOOGLE_CONSUMER_DOMAINS,
            PlatformSettingKeys.GITHUB_TOKEN_HOSTS,
            PlatformSettingKeys.SIGNUP_MODE,
            PlatformSettingKeys.TERMS_URL,
            PlatformSettingKeys.PRIVACY_URL,
            PlatformSettingKeys.CLI_INSTALL,
            PlatformSettingKeys.MAX_PROJECTS_PER_ORGANIZATION,
            PlatformSettingKeys.ORGANIZATIONS_PER_PERSON,
            PlatformSettingKeys.NEW_ORGANIZATION_SETTINGS,
            PlatformSettingKeys.RESTRICTED_INTEGRATIONS,
            PlatformSettingKeys.GITHUB_APP_WEBHOOK_SECRET,
            PlatformSettingKeys.GITHUB_APP_INSTALL_URL,
            PlatformSettingKeys.INVITATIONS_MAX_OPEN_PER_ORG,
            PlatformSettingKeys.INVITATIONS_SENDS_PER_HOUR_PER_ORG,
            PlatformSettingKeys.INVITATIONS_SENDS_PER_DAY_PER_ADDRESS,
            PlatformSettingKeys.INVITATIONS_SENDS_PER_HOUR_OVERALL,
            PlatformSettingKeys.EMAIL_ENABLED,
            PlatformSettingKeys.EMAIL_SMTP_HOST,
            PlatformSettingKeys.EMAIL_SMTP_PORT,
            PlatformSettingKeys.EMAIL_SMTP_TLS,
            PlatformSettingKeys.EMAIL_SMTP_USERNAME,
            PlatformSettingKeys.EMAIL_SMTP_PASSWORD,
            PlatformSettingKeys.EMAIL_FROM_ADDRESS,
            PlatformSettingKeys.EMAIL_FROM_NAME,
            PlatformSettingKeys.EMAIL_REPLY_TO,
        )

    /** An organization's connections that are not tokens; every INTEGRATION_TOKEN key is the organization's too. */
    val ORG_KEYS: Set<String> =
        setOf(
            DeliverySettingKeys.GITHUB_ORG,
            DeliverySettingKeys.BOT_GITHUB_LOGIN,
            DeliverySettingKeys.DOC_STORAGE_TARGETS,
            DeliverySettingKeys.S3_ACCESS_KEY,
            DeliverySettingKeys.S3_SECRET_KEY,
            DeliverySettingKeys.S3_REGION,
            DeliverySettingKeys.S3_BUCKET,
            DeliverySettingKeys.S3_FOLDER,
            DeliverySettingKeys.SLACK_PROJECT,
            DeliverySettingKeys.QA_TEST_SERVER_URL,
            SourceSettingKeys.JIRA,
            SourceSettingKeys.GIT,
            SourceSettingKeys.FIGMA,
            SourceSettingKeys.CONFLUENCE,
            SourceSettingKeys.DATA_API,
            SourceSettingKeys.CLOUDWATCH,
        )

    fun levelOf(
        key: String,
        category: SettingsCategory,
    ): SettingLevel =
        when {
            key in PLATFORM_KEYS -> SettingLevel.PLATFORM
            category == SettingsCategory.INTEGRATION_TOKEN || key in ORG_KEYS -> SettingLevel.ORG
            else -> SettingLevel.PROJECT
        }
}
