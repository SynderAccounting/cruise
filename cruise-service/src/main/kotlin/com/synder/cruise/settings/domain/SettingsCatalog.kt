package com.synder.cruise.settings.domain

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.integration.IntegrationKeys
import com.synder.cruise.settings.domain.SettingSection.ORG_AI_ENGINE_KEYS
import com.synder.cruise.settings.domain.SettingSection.ORG_CIRCLECI
import com.synder.cruise.settings.domain.SettingSection.ORG_CLAUDE
import com.synder.cruise.settings.domain.SettingSection.ORG_CLOUDWATCH
import com.synder.cruise.settings.domain.SettingSection.ORG_CONFLUENCE
import com.synder.cruise.settings.domain.SettingSection.ORG_DATA_API
import com.synder.cruise.settings.domain.SettingSection.ORG_FIGMA
import com.synder.cruise.settings.domain.SettingSection.ORG_FILES
import com.synder.cruise.settings.domain.SettingSection.ORG_GITHUB
import com.synder.cruise.settings.domain.SettingSection.ORG_JIRA
import com.synder.cruise.settings.domain.SettingSection.ORG_SLACK
import com.synder.cruise.settings.domain.SettingSection.ORG_TEST_SERVER
import com.synder.cruise.settings.domain.SettingSection.PLATFORM_AGENT_BUILDS
import com.synder.cruise.settings.domain.SettingSection.PLATFORM_AGENT_SESSIONS
import com.synder.cruise.settings.domain.SettingSection.PLATFORM_EMAIL
import com.synder.cruise.settings.domain.SettingSection.PLATFORM_EXECUTION
import com.synder.cruise.settings.domain.SettingSection.PLATFORM_INTEGRATIONS
import com.synder.cruise.settings.domain.SettingSection.PLATFORM_INVITATIONS
import com.synder.cruise.settings.domain.SettingSection.PLATFORM_SCHEDULING
import com.synder.cruise.settings.domain.SettingSection.PLATFORM_SIGNUP
import com.synder.cruise.settings.domain.SettingSection.PLATFORM_SOURCES
import com.synder.cruise.settings.domain.SettingSection.PLATFORM_WATCHDOG
import com.synder.cruise.settings.domain.SettingSection.PROJECT_AI_ENGINES
import com.synder.cruise.settings.domain.SettingSection.PROJECT_EXECUTION
import com.synder.cruise.settings.domain.SettingSection.PROJECT_GITHUB_INTAKE
import com.synder.cruise.settings.domain.SettingSection.PROJECT_JIRA
import com.synder.cruise.settings.domain.SettingSection.PROJECT_NOTIFICATIONS
import com.synder.cruise.settings.domain.SettingSection.PROJECT_PR_REVIEW
import com.synder.cruise.settings.domain.SettingSection.PROJECT_QA
import com.synder.cruise.settings.domain.SettingSection.PROJECT_REPOSITORIES
import com.synder.cruise.settings.domain.SettingSection.PROJECT_SOURCES
import com.synder.cruise.settings.domain.SettingSection.PROJECT_TASKS
import com.synder.cruise.sources.SourceSettingKeys

/**
 * Every settings key the portal reads, on exactly one page and in page order. A key that is seeded, read or edited must
 * be placed here or the catalog's tests fail; unread keys move to [retired].
 */
object SettingsCatalog {
    val entries: List<SettingsCatalogEntry> =
        listOf(
            // Project settings
            project(DeliverySettingKeys.MODELS_BY_PHASE, PROJECT_AI_ENGINES, SettingEditor.custom("models-by-phase")),
            project(DeliverySettingKeys.ENGINE_AUTH, PROJECT_AI_ENGINES, SettingEditor.custom("engine-auth")),
            project(DeliverySettingKeys.MAX_TURNS_PER_PHASE, PROJECT_EXECUTION, SettingEditor.NUMBER),
            project(DeliverySettingKeys.AUTO_START_ENABLED, PROJECT_EXECUTION, SettingEditor.TOGGLE),
            project(DeliverySettingKeys.NEW_TASKS_RUN_WITH_SKILLS, PROJECT_EXECUTION, SettingEditor.TOGGLE),
            project(DeliverySettingKeys.NPM_PROVISION_ENABLED, PROJECT_EXECUTION, SettingEditor.TOGGLE),
            project(DeliverySettingKeys.IMPLEMENT_EXECUTOR, PROJECT_EXECUTION, SettingEditor.custom("executor")),
            project(DeliverySettingKeys.ANALYST_EXECUTOR, PROJECT_EXECUTION, SettingEditor.custom("executor")),
            project(DeliverySettingKeys.EXTERNAL_LEASE_MINUTES, PROJECT_EXECUTION, SettingEditor.NUMBER),
            project(DeliverySettingKeys.EXTERNAL_LEASE_EXPIRY_LIMIT, PROJECT_EXECUTION, SettingEditor.NUMBER),
            // These matter only to QA agents, so feature = QA, though they stay in Execution.
            project(DeliverySettingKeys.QA_AGENT_RESOLUTION_MODE, PROJECT_EXECUTION, SettingEditor.TEXT, feature = SettingFeature.QA),
            project(DeliverySettingKeys.QA_CLARIFICATION_MAX_ROUNDS, PROJECT_EXECUTION, SettingEditor.NUMBER, feature = SettingFeature.QA),
            project(DeliverySettingKeys.QA_AGENT_SILENCE_MINUTES, PROJECT_EXECUTION, SettingEditor.NUMBER, feature = SettingFeature.QA),
            project(DeliverySettingKeys.CHAT_MAX_TURNS, PROJECT_EXECUTION, SettingEditor.NUMBER),
            project(DeliverySettingKeys.JIRA_SYNC_ENABLED, PROJECT_JIRA, SettingEditor.TOGGLE),
            project(DeliverySettingKeys.JIRA_PROJECT_KEY, PROJECT_JIRA, SettingEditor.custom("jira-project")),
            project(DeliverySettingKeys.JIRA_READY_STATUS, PROJECT_JIRA, SettingEditor.custom("jira-ready-status")),
            project(DeliverySettingKeys.JIRA_SYNC_LABEL, PROJECT_JIRA, SettingEditor.TEXT),
            project(DeliverySettingKeys.AUTO_JIRA_TRANSITIONS_ENABLED, PROJECT_JIRA, SettingEditor.TOGGLE),
            project(DeliverySettingKeys.ASSIGN_RECOMMENDED_REVIEWER, PROJECT_JIRA, SettingEditor.TOGGLE),
            project(DeliverySettingKeys.JIRA_STATUS_MAP, PROJECT_JIRA, SettingEditor.custom("jira-status-map")),
            project(DeliverySettingKeys.PHASES_BY_ISSUE_TYPE, PROJECT_JIRA, SettingEditor.custom("phases-by-issue-type")),
            project(DeliverySettingKeys.JIRA_CREATE_DEFAULTS, PROJECT_JIRA, SettingEditor.JSON),
            project(DeliverySettingKeys.JIRA_CONTEXT_FIELDS, PROJECT_JIRA, SettingEditor.JSON),
            project(DeliverySettingKeys.JIRA_AI_LABEL, PROJECT_JIRA, SettingEditor.TEXT),
            project(DeliverySettingKeys.TARGET_REPOS, PROJECT_REPOSITORIES, SettingEditor.JSON),
            project(DeliverySettingKeys.PRIMARY_REPO, PROJECT_REPOSITORIES, SettingEditor.TEXT),
            project(DeliverySettingKeys.BASE_BRANCH, PROJECT_REPOSITORIES, SettingEditor.TEXT),
            project(DeliverySettingKeys.BRANCH_AI_MARKER, PROJECT_REPOSITORIES, SettingEditor.TEXT),
            project(DeliverySettingKeys.TASK_KEY_PREFIX, PROJECT_TASKS, SettingEditor.TEXT),
            project(DeliverySettingKeys.NEW_TASK_TARGET, PROJECT_TASKS, SettingEditor.TEXT),
            project(DeliverySettingKeys.NOTIFICATIONS, PROJECT_NOTIFICATIONS, SettingEditor.custom("notifications")),
            project(DeliverySettingKeys.SLACK_TASK_NOTICES, PROJECT_NOTIFICATIONS, SettingEditor.TOGGLE),
            project(DeliverySettingKeys.CLOSE_BY_ROLE, PROJECT_TASKS, SettingEditor.custom("close-by-role")),
            project(DeliverySettingKeys.GITHUB_INTAKE_ENABLED, PROJECT_GITHUB_INTAKE, SettingEditor.TOGGLE),
            project(DeliverySettingKeys.GITHUB_INTAKE_WEBHOOKS, PROJECT_GITHUB_INTAKE, SettingEditor.TOGGLE),
            project(DeliverySettingKeys.GITHUB_INTAKE_LABEL, PROJECT_GITHUB_INTAKE, SettingEditor.TEXT),
            project(DeliverySettingKeys.GITHUB_INTAKE_TYPE_LABELS, PROJECT_GITHUB_INTAKE, SettingEditor.JSON),
            project(DeliverySettingKeys.BRANCH_SLUG_MAX, PROJECT_REPOSITORIES, SettingEditor.NUMBER),
            project(DeliverySettingKeys.REPO_REFRESH_ENABLED, PROJECT_REPOSITORIES, SettingEditor.TOGGLE),
            project(DeliverySettingKeys.APPROVAL_THRESHOLD, PROJECT_PR_REVIEW, SettingEditor.NUMBER),
            project(DeliverySettingKeys.AUTO_REREQUEST_REVIEWERS_ENABLED, PROJECT_PR_REVIEW, SettingEditor.TOGGLE),
            project(DeliverySettingKeys.GITHUB_APPROVE_PHASES, PROJECT_PR_REVIEW, SettingEditor.MULTISELECT),
            project(DeliverySettingKeys.PR_FIX_CI, PROJECT_PR_REVIEW, SettingEditor.TOGGLE),
            project(DeliverySettingKeys.PR_FIX_CI_MAX_ATTEMPTS, PROJECT_PR_REVIEW, SettingEditor.NUMBER),
            project(DeliverySettingKeys.PR_MERGE_ENABLED, PROJECT_PR_REVIEW, SettingEditor.TOGGLE),
            project(DeliverySettingKeys.PR_MERGE_METHOD, PROJECT_PR_REVIEW, SettingEditor.TEXT),
            project(DeliverySettingKeys.PR_MERGE_DELETE_BRANCH, PROJECT_PR_REVIEW, SettingEditor.TOGGLE),
            project(DeliverySettingKeys.REVIEW_COMMENT_NOISE_RULES, PROJECT_PR_REVIEW, SettingEditor.JSON),
            project(DeliverySettingKeys.REPO_REVIEWERS, PROJECT_PR_REVIEW, SettingEditor.custom("repo-reviewers")),
            project(DeliverySettingKeys.FRONTEND_PATHS, PROJECT_PR_REVIEW, SettingEditor.TEXT),
            project(DeliverySettingKeys.REVIEWERS_FRONTEND, PROJECT_PR_REVIEW, SettingEditor.custom("github-users")),
            project(DeliverySettingKeys.REVIEWERS_BOTS, PROJECT_PR_REVIEW, SettingEditor.custom("github-users")),
            project(DeliverySettingKeys.EARLY_REVIEWERS_PHASE, PROJECT_PR_REVIEW, SettingEditor.TEXT),
            project(DeliverySettingKeys.BOT_REVIEWERS_COUNT, PROJECT_PR_REVIEW, SettingEditor.NUMBER),
            project(DeliverySettingKeys.REVIEW_ROUNDS_MAX, PROJECT_PR_REVIEW, SettingEditor.NUMBER),
            project(DeliverySettingKeys.REVIEW_BOTS_WAIT_MINUTES, PROJECT_PR_REVIEW, SettingEditor.NUMBER),
            project(DeliverySettingKeys.PR_GROWTH_MAX_PERCENT, PROJECT_PR_REVIEW, SettingEditor.NUMBER),
            project(DeliverySettingKeys.PR_GROWTH_UNCOUNTED_PATHS, PROJECT_PR_REVIEW, SettingEditor.JSON),
            project(DeliverySettingKeys.ASSIGNEE_REVIEWER_ENABLED, PROJECT_PR_REVIEW, SettingEditor.TOGGLE),
            project(DeliverySettingKeys.PR_MAX_FILES_BACKEND, PROJECT_PR_REVIEW, SettingEditor.NUMBER),
            project(DeliverySettingKeys.PR_MAX_LINES_BACKEND, PROJECT_PR_REVIEW, SettingEditor.NUMBER),
            project(DeliverySettingKeys.PR_MAX_FILES_FRONTEND, PROJECT_PR_REVIEW, SettingEditor.NUMBER),
            project(DeliverySettingKeys.PR_TITLE_FORMAT, PROJECT_PR_REVIEW, SettingEditor.TEXT),
            project(DeliverySettingKeys.TDD_REQUIRED, PROJECT_PR_REVIEW, SettingEditor.TOGGLE),
            project(DeliverySettingKeys.RUN_TESTS_IN_SESSIONS, PROJECT_PR_REVIEW, SettingEditor.TOGGLE),
            project(DeliverySettingKeys.MAX_HANDOFF_DOC_CHARS, PROJECT_PR_REVIEW, SettingEditor.NUMBER),
            qa(DeliverySettingKeys.QA_HANDOVER_ENABLED, SettingEditor.TOGGLE),
            qa(DeliverySettingKeys.QA_HANDOVER_NOTES_FIELD, SettingEditor.TEXT),
            qa(DeliverySettingKeys.QA_HANDOVER_MIGRATION_FIELD, SettingEditor.TEXT),
            qa(DeliverySettingKeys.QA_HANDOVER_AGENT_WAIT_MINUTES, SettingEditor.NUMBER),
            qa(DeliverySettingKeys.QA_DEV_TESTING_LABEL, SettingEditor.custom("jira-label")),
            qa(DeliverySettingKeys.QA_BUGFIX_ENABLED, SettingEditor.TOGGLE),
            qa(DeliverySettingKeys.QA_BUGFIX_AUTO_MERGE, SettingEditor.TOGGLE),
            qa(DeliverySettingKeys.QA_BUGFIX_MAX_REVIEW_ATTEMPTS, SettingEditor.NUMBER),
            qa(DeliverySettingKeys.QA_BUGFIX_AUTO_REWORK, SettingEditor.TOGGLE),
            qa(DeliverySettingKeys.BUG_STATUS_MAP, SettingEditor.custom("bug-status-map")),
            qa(DeliverySettingKeys.REWORK_TRIAGE_ENABLED, SettingEditor.TOGGLE),
            qa(DeliverySettingKeys.REWORK_EVIDENCE_WINDOW_MINUTES, SettingEditor.NUMBER),
            project(SourceSettingKeys.PHASES, PROJECT_SOURCES, SettingEditor.JSON),
            // Organization settings → Connections
            connection(IntegrationKeys.JIRA_URL, ORG_JIRA, SettingEditor.TEXT),
            connection(IntegrationKeys.JIRA_EMAIL, ORG_JIRA, SettingEditor.TEXT),
            connection(IntegrationKeys.JIRA_TOKEN, ORG_JIRA, SettingEditor.SECRET),
            // Written by Connect with Atlassian, never by a page.
            connection(IntegrationKeys.JIRA_OAUTH, ORG_JIRA, SettingEditor.SECRET, overridable = false),
            org(SourceSettingKeys.JIRA, ORG_JIRA, SettingEditor.JSON),
            connection(IntegrationKeys.GITHUB_TOKEN, ORG_GITHUB, SettingEditor.SECRET),
            org(DeliverySettingKeys.GITHUB_ORG, ORG_GITHUB, SettingEditor.TEXT),
            org(DeliverySettingKeys.BOT_GITHUB_LOGIN, ORG_GITHUB, SettingEditor.TEXT),
            org(SourceSettingKeys.GIT, ORG_GITHUB, SettingEditor.JSON),
            connection(IntegrationKeys.CIRCLECI_TOKEN, ORG_CIRCLECI, SettingEditor.SECRET),
            connection(IntegrationKeys.FIGMA_TOKEN, ORG_FIGMA, SettingEditor.SECRET),
            org(SourceSettingKeys.FIGMA, ORG_FIGMA, SettingEditor.JSON),
            connection(IntegrationKeys.CONFLUENCE_EMAIL, ORG_CONFLUENCE, SettingEditor.TEXT),
            connection(IntegrationKeys.CONFLUENCE_TOKEN, ORG_CONFLUENCE, SettingEditor.SECRET),
            org(SourceSettingKeys.CONFLUENCE, ORG_CONFLUENCE, SettingEditor.JSON),
            connection(IntegrationKeys.DATA_API_TOKEN, ORG_DATA_API, SettingEditor.SECRET),
            org(SourceSettingKeys.DATA_API, ORG_DATA_API, SettingEditor.JSON),
            connection(IntegrationKeys.CLOUDWATCH_ACCESS_KEY_ID, ORG_CLOUDWATCH, SettingEditor.SECRET),
            connection(IntegrationKeys.CLOUDWATCH_SECRET_ACCESS_KEY, ORG_CLOUDWATCH, SettingEditor.SECRET),
            org(SourceSettingKeys.CLOUDWATCH, ORG_CLOUDWATCH, SettingEditor.JSON),
            // Read through the organization's Slack project (`slack.project`), so a project row would be read by nobody.
            connection(IntegrationKeys.SLACK_TOKEN, ORG_SLACK, SettingEditor.SECRET, overridable = false),
            connection(IntegrationKeys.SLACK_SIGNING_SECRET, ORG_SLACK, SettingEditor.SECRET, overridable = false),
            org(DeliverySettingKeys.SLACK_PROJECT, ORG_SLACK, SettingEditor.TEXT, overridable = false),
            connection(IntegrationKeys.TEST_SERVER_BASE_URL, ORG_TEST_SERVER, SettingEditor.TEXT, feature = SettingFeature.QA),
            connection(IntegrationKeys.TEST_SERVER_EMAIL, ORG_TEST_SERVER, SettingEditor.TEXT, feature = SettingFeature.QA),
            connection(IntegrationKeys.TEST_SERVER_PASSWORD, ORG_TEST_SERVER, SettingEditor.SECRET, feature = SettingFeature.QA),
            connection(IntegrationKeys.TEST_SERVER_STATUS_PATH, ORG_TEST_SERVER, SettingEditor.TEXT, feature = SettingFeature.QA),
            connection(IntegrationKeys.TEST_SERVER_START_PATH, ORG_TEST_SERVER, SettingEditor.TEXT, feature = SettingFeature.QA),
            connection(IntegrationKeys.TEST_SERVER_NUMBER_FIELD, ORG_TEST_SERVER, SettingEditor.TEXT, feature = SettingFeature.QA),
            org(DeliverySettingKeys.QA_TEST_SERVER_URL, ORG_TEST_SERVER, SettingEditor.TEXT, feature = SettingFeature.QA),
            org(DeliverySettingKeys.DOC_STORAGE_TARGETS, ORG_FILES, SettingEditor.MULTISELECT),
            org(DeliverySettingKeys.S3_ACCESS_KEY, ORG_FILES, SettingEditor.SECRET),
            org(DeliverySettingKeys.S3_SECRET_KEY, ORG_FILES, SettingEditor.SECRET),
            org(DeliverySettingKeys.S3_REGION, ORG_FILES, SettingEditor.TEXT),
            org(DeliverySettingKeys.S3_BUCKET, ORG_FILES, SettingEditor.TEXT),
            org(DeliverySettingKeys.S3_FOLDER, ORG_FILES, SettingEditor.TEXT),
            connection(IntegrationKeys.OPENAI_API_KEY, ORG_AI_ENGINE_KEYS, SettingEditor.SECRET),
            connection(IntegrationKeys.GEMINI_API_KEY, ORG_AI_ENGINE_KEYS, SettingEditor.SECRET),
            // No connection test: a check would spend the owner's credit or the key's.
            connection(IntegrationKeys.CLAUDE_CODE_OAUTH_TOKEN, ORG_CLAUDE, SettingEditor.SECRET),
            connection(IntegrationKeys.CLAUDE_SUBSCRIPTION_OWNER, ORG_CLAUDE, SettingEditor.TEXT),
            connection(IntegrationKeys.ANTHROPIC_API_KEY, ORG_CLAUDE, SettingEditor.SECRET),
            // The server's settings
            platform(DeliverySettingKeys.REPOS_BASE_PATH, PLATFORM_EXECUTION, SettingEditor.TEXT),
            platform(PlatformSettingKeys.CLI_INSTALL, PLATFORM_EXECUTION, SettingEditor.MARKDOWN),
            platform(DeliverySettingKeys.CLAUDE_BINARY, PLATFORM_EXECUTION, SettingEditor.TEXT),
            platform(DeliverySettingKeys.CODEX_BINARY, PLATFORM_EXECUTION, SettingEditor.TEXT),
            platform(DeliverySettingKeys.GEMINI_BINARY, PLATFORM_EXECUTION, SettingEditor.TEXT),
            platform(DeliverySettingKeys.CLAUDE_MODELS, PLATFORM_EXECUTION, SettingEditor.custom("model-names")),
            platform(DeliverySettingKeys.CODEX_MODELS, PLATFORM_EXECUTION, SettingEditor.custom("model-names")),
            platform(DeliverySettingKeys.GEMINI_MODELS, PLATFORM_EXECUTION, SettingEditor.custom("model-names")),
            platform(DeliverySettingKeys.MAX_CONCURRENT_SESSIONS, PLATFORM_EXECUTION, SettingEditor.NUMBER),
            platform(DeliverySettingKeys.SESSION_SANDBOX, PLATFORM_EXECUTION, SettingEditor.TEXT),
            platform(DeliverySettingKeys.GIT_TIMEOUT_MINUTES, PLATFORM_EXECUTION, SettingEditor.NUMBER),
            platform(DeliverySettingKeys.HTTP_CONNECT_TIMEOUT_SECONDS, PLATFORM_EXECUTION, SettingEditor.NUMBER),
            platform(DeliverySettingKeys.HTTP_READ_TIMEOUT_SECONDS, PLATFORM_EXECUTION, SettingEditor.NUMBER),
            platform(DeliverySettingKeys.PHASE_START_MAX_PREPARE_MINUTES, PLATFORM_EXECUTION, SettingEditor.NUMBER),
            platform(DeliverySettingKeys.NODE_MODULES_WARMUP_WAIT_SECONDS, PLATFORM_EXECUTION, SettingEditor.NUMBER),
            platform(DeliverySettingKeys.CHAT_TURN_TIMEOUT_MINUTES, PLATFORM_EXECUTION, SettingEditor.NUMBER),
            platform(DeliverySettingKeys.CHAT_TURNS_PER_ORGANIZATION, PLATFORM_EXECUTION, SettingEditor.NUMBER),
            platform(DeliverySettingKeys.AGENT_GRADLE_JVM_ARGS, PLATFORM_AGENT_BUILDS, SettingEditor.TEXT),
            platform(DeliverySettingKeys.AGENT_GRADLE_FORK_MAX_HEAP, PLATFORM_AGENT_BUILDS, SettingEditor.TEXT),
            platform(DeliverySettingKeys.AGENT_CODENARC_HEAP, PLATFORM_AGENT_BUILDS, SettingEditor.TEXT),
            platform(DeliverySettingKeys.QUEUE_POLL_INTERVAL_MS, PLATFORM_SCHEDULING, SettingEditor.MINUTES_FROM_MS),
            platform(DeliverySettingKeys.REVIEW_CHECK_INTERVAL_MS, PLATFORM_SCHEDULING, SettingEditor.MINUTES_FROM_MS),
            platform(DeliverySettingKeys.JIRA_SYNC_INTERVAL_MS, PLATFORM_SCHEDULING, SettingEditor.MINUTES_FROM_MS),
            platform(DeliverySettingKeys.REPO_REFRESH_INTERVAL_MS, PLATFORM_SCHEDULING, SettingEditor.MINUTES_FROM_MS),
            platform(DeliverySettingKeys.PHASE_WATCHDOG_ENABLED, PLATFORM_WATCHDOG, SettingEditor.TOGGLE),
            platform(DeliverySettingKeys.PHASE_IDLE_TIMEOUT_MS, PLATFORM_WATCHDOG, SettingEditor.MINUTES_FROM_MS),
            platform(DeliverySettingKeys.PHASE_WATCHDOG_INTERVAL_MS, PLATFORM_WATCHDOG, SettingEditor.MINUTES_FROM_MS),
            platform(DeliverySettingKeys.PHASE_WATCHDOG_MAX_RESTARTS, PLATFORM_WATCHDOG, SettingEditor.NUMBER),
            platform(DeliverySettingKeys.SESSION_MAX_MINUTES, PLATFORM_WATCHDOG, SettingEditor.NUMBER),
            platform(DeliverySettingKeys.RECONCILE_MAX_RESUMES, PLATFORM_WATCHDOG, SettingEditor.NUMBER),
            platform(DeliverySettingKeys.CLAUDE_CREDIT_EXHAUSTED_PATTERNS, PLATFORM_AGENT_SESSIONS, SettingEditor.JSON),
            platform(DeliverySettingKeys.CLAUDE_INVALID_KEY_PATTERNS, PLATFORM_AGENT_SESSIONS, SettingEditor.JSON),
            platform(DeliverySettingKeys.CLAUDE_RATE_LIMIT_PATTERNS, PLATFORM_AGENT_SESSIONS, SettingEditor.JSON),
            platform(DeliverySettingKeys.CLAUDE_INVALID_TOKEN_PATTERNS, PLATFORM_AGENT_SESSIONS, SettingEditor.JSON),
            platform(DeliverySettingKeys.CLAUDE_PAUSE_RETRY_MINUTES, PLATFORM_AGENT_SESSIONS, SettingEditor.NUMBER),
            platform(DeliverySettingKeys.GEMINI_QUOTA_PATTERNS, PLATFORM_AGENT_SESSIONS, SettingEditor.JSON),
            platform(SourceSettingKeys.COLLECTOR, PLATFORM_SOURCES, SettingEditor.JSON),
            platform(PlatformSettingKeys.SIGNUP_MODE, PLATFORM_SIGNUP, SettingEditor.TEXT),
            platform(PlatformSettingKeys.COMPANY_DOMAINS, PLATFORM_SIGNUP, SettingEditor.JSON),
            platform(PlatformSettingKeys.GOOGLE_CONSUMER_DOMAINS, PLATFORM_SIGNUP, SettingEditor.JSON),
            platform(PlatformSettingKeys.TERMS_URL, PLATFORM_SIGNUP, SettingEditor.TEXT),
            platform(PlatformSettingKeys.PRIVACY_URL, PLATFORM_SIGNUP, SettingEditor.TEXT),
            platform(PlatformSettingKeys.MAX_PROJECTS_PER_ORGANIZATION, PLATFORM_SIGNUP, SettingEditor.NUMBER),
            platform(PlatformSettingKeys.ORGANIZATIONS_PER_PERSON, PLATFORM_SIGNUP, SettingEditor.NUMBER),
            platform(PlatformSettingKeys.NEW_ORGANIZATION_SETTINGS, PLATFORM_SIGNUP, SettingEditor.JSON),
            platform(PlatformSettingKeys.RESTRICTED_INTEGRATIONS, PLATFORM_INTEGRATIONS, SettingEditor.custom("integrations")),
            platform(PlatformSettingKeys.GITHUB_APP_WEBHOOK_SECRET, PLATFORM_INTEGRATIONS, SettingEditor.SECRET),
            platform(PlatformSettingKeys.GITHUB_APP_INSTALL_URL, PLATFORM_INTEGRATIONS, SettingEditor.TEXT),
            platform(PlatformSettingKeys.GITHUB_TOKEN_HOSTS, PLATFORM_INTEGRATIONS, SettingEditor.JSON),
            platform(PlatformSettingKeys.INVITATIONS_MAX_OPEN_PER_ORG, PLATFORM_INVITATIONS, SettingEditor.NUMBER),
            platform(PlatformSettingKeys.INVITATIONS_SENDS_PER_HOUR_PER_ORG, PLATFORM_INVITATIONS, SettingEditor.NUMBER),
            platform(PlatformSettingKeys.INVITATIONS_SENDS_PER_DAY_PER_ADDRESS, PLATFORM_INVITATIONS, SettingEditor.NUMBER),
            platform(PlatformSettingKeys.INVITATIONS_SENDS_PER_HOUR_OVERALL, PLATFORM_INVITATIONS, SettingEditor.NUMBER),
            platform(PlatformSettingKeys.EMAIL_ENABLED, PLATFORM_EMAIL, SettingEditor.TOGGLE),
            platform(PlatformSettingKeys.EMAIL_SMTP_HOST, PLATFORM_EMAIL, SettingEditor.TEXT),
            platform(PlatformSettingKeys.EMAIL_SMTP_PORT, PLATFORM_EMAIL, SettingEditor.NUMBER),
            platform(PlatformSettingKeys.EMAIL_SMTP_TLS, PLATFORM_EMAIL, SettingEditor.TEXT),
            platform(PlatformSettingKeys.EMAIL_SMTP_USERNAME, PLATFORM_EMAIL, SettingEditor.SECRET),
            platform(PlatformSettingKeys.EMAIL_SMTP_PASSWORD, PLATFORM_EMAIL, SettingEditor.SECRET),
            platform(PlatformSettingKeys.EMAIL_FROM_ADDRESS, PLATFORM_EMAIL, SettingEditor.TEXT),
            platform(PlatformSettingKeys.EMAIL_FROM_NAME, PLATFORM_EMAIL, SettingEditor.TEXT),
            platform(PlatformSettingKeys.EMAIL_REPLY_TO, PLATFORM_EMAIL, SettingEditor.TEXT),
        )

    /**
     * Sections a Project Manager or Lead never changes, even as a project's own value (what the organization pays with), each
     * with the name its refusal uses.
     */
    val ORGANIZATION_MANAGERS_SECTIONS: Map<SettingSection, String> =
        mapOf(
            SettingSection.ORG_CLAUDE to "the Claude subscription",
            SettingSection.ORG_AI_ENGINE_KEYS to "the AI engine keys",
        )

    /** Keys that are not read, each with why — kept off every page, and known so a test does not ask for them. */
    val retired: Map<String, String> = emptyMap()

    private val byKey: Map<String, SettingsCatalogEntry> = entries.associateBy { it.key }

    fun entry(key: String): SettingsCatalogEntry? = byKey[key]

    /** The entries whose page is [level]'s, in the page's order. */
    fun of(level: SettingLevel): List<SettingsCatalogEntry> = entries.filter { it.homeLevel == level }

    /** Whether a row of [key] on [level] is a project's own value of its organization's setting. */
    fun isOverride(
        key: String,
        level: SettingLevel,
    ): Boolean = level == SettingLevel.PROJECT && entry(key)?.overridable == true

    /**
     * Project settings that name what one project works on, each with what it names. Never an organization default nor a
     * new-organization value (the Jira project has no fallback: a guess would take someone else's issues).
     */
    val PROJECTS_OWN: Map<String, String> =
        mapOf(
            DeliverySettingKeys.JIRA_PROJECT_KEY to "is the Jira project a project of the organization works on",
            DeliverySettingKeys.TARGET_REPOS to "names the repositories a project of the organization works on",
            DeliverySettingKeys.PRIMARY_REPO to "names the repository a project of the organization works on first",
            DeliverySettingKeys.REPO_REVIEWERS to "names the organization's own reviewers on GitHub",
            DeliverySettingKeys.REVIEWERS_FRONTEND to "names the organization's own reviewers on GitHub",
            DeliverySettingKeys.REVIEWERS_BOTS to "names the organization's own bots on GitHub",
        )

    /**
     * Project settings seeded as a row of every project on creation (`ProjectService`'s seeds, held equal by a test); an
     * organization value would never be read.
     */
    val SEEDED_IN_EVERY_PROJECT: Set<String> = setOf(SourceSettingKeys.PHASES, DeliverySettingKeys.JIRA_SYNC_ENABLED)

    /**
     * Whether an organization may hold [key] as a default its projects follow until they set their own: a project setting that is
     * no secret, not QA's, and in neither [PROJECTS_OWN] nor [SEEDED_IN_EVERY_PROJECT]. Defaults for projects and the
     * new-organization template follow this rule.
     */
    fun mayBeProjectDefault(key: String): Boolean =
        entry(key)?.let {
            it.homeLevel == SettingLevel.PROJECT && !it.encrypted && it.feature == null && key !in PROJECTS_OWN && key !in SEEDED_IN_EVERY_PROJECT
        } == true

    /** Whether a row of [key] on [level] is an organization's default for its projects ([mayBeProjectDefault]). */
    fun isProjectDefault(
        key: String,
        level: SettingLevel,
    ): Boolean = level == SettingLevel.ORG && mayBeProjectDefault(key)

    private fun project(
        key: String,
        section: SettingSection,
        editor: String,
        feature: SettingFeature? = null,
    ) = SettingsCatalogEntry(key, SettingsCategory.DELIVERY_SETTING, section, editor, feature = feature)

    private fun qa(
        key: String,
        editor: String,
    ) = SettingsCatalogEntry(key, SettingsCategory.DELIVERY_SETTING, PROJECT_QA, editor, feature = SettingFeature.QA)

    /** An organization's setting that is not a credential row of an integration. */
    private fun org(
        key: String,
        section: SettingSection,
        editor: String,
        overridable: Boolean = true,
        feature: SettingFeature? = null,
    ) = SettingsCatalogEntry(key, SettingsCategory.DELIVERY_SETTING, section, editor, overridable = overridable, feature = feature)

    /** An integration's address or credential ([IntegrationKeys]). */
    private fun connection(
        key: String,
        section: SettingSection,
        editor: String,
        overridable: Boolean = true,
        feature: SettingFeature? = null,
    ) = SettingsCatalogEntry(key, SettingsCategory.INTEGRATION_TOKEN, section, editor, overridable, feature)

    private fun platform(
        key: String,
        section: SettingSection,
        editor: String,
    ) = SettingsCatalogEntry(key, SettingsCategory.DELIVERY_SETTING, section, editor)
}
