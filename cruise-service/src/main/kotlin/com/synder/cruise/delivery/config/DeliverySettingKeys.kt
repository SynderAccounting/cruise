package com.synder.cruise.delivery.config

/** Single source of truth for delivery.* setting keys and their built-in defaults. */
object DeliverySettingKeys {
    const val MAX_CONCURRENT_SESSIONS = "delivery.max-concurrent-sessions"
    const val MAX_TURNS_PER_PHASE = "delivery.max-turns-per-phase"
    const val CLAUDE_BINARY = "delivery.claude-binary"
    const val REPOS_BASE_PATH = "delivery.repos-base-path"

    /** Minutes a git command may run before it is killed and reported as failed; default 15. A first clone of a huge repository may need more. */
    const val GIT_TIMEOUT_MINUTES = "delivery.git-timeout-minutes"

    /** Seconds an integration HTTP request may take to connect (default 10) and to receive its whole answer (default 120), before it fails as an I/O error. */
    const val HTTP_CONNECT_TIMEOUT_SECONDS = "delivery.http-connect-timeout-seconds"
    const val HTTP_READ_TIMEOUT_SECONDS = "delivery.http-read-timeout-seconds"

    /** Max agent turns for one chat response. */
    const val CHAT_MAX_TURNS = "delivery.chat-max-turns"

    /** Minutes before a hung chat turn is killed and marked FAILED. */
    const val CHAT_TURN_TIMEOUT_MINUTES = "delivery.chat-turn-timeout-minutes"

    /**
     * Chat turns one organization may run at once; each is a Claude CLI outside the session slots. A turn past the cap is
     * refused before it starts. Only an organization with a session limit of its own is capped. Default 2; below 1 reads as 2.
     */
    const val CHAT_TURNS_PER_ORGANIZATION = "delivery.chat-turns-per-organization"

    const val QUEUE_POLL_INTERVAL_MS = "delivery.queue-poll-interval-ms"
    const val REVIEW_CHECK_INTERVAL_MS = "delivery.review-check-interval-ms"

    /** Milliseconds between polls of the sources (Jira, and GitHub issues where a project takes them). */
    const val JIRA_SYNC_INTERVAL_MS = "delivery.jira-sync-interval-ms"
    const val JIRA_SYNC_ENABLED = "delivery.jira-sync-enabled"
    const val AUTO_START_ENABLED = "delivery.auto-start-enabled"

    /**
     * New tasks run with skills: whether a new task runs its analysis and implementation phases with the skills the project
     * maps to them (on by default) — each such phase with a skill mapped starts with its skills on. Off, a task turns them on
     * phase by phase.
     */
    const val NEW_TASKS_RUN_WITH_SKILLS = "delivery.new-tasks-run-with-skills"
    const val REPO_REFRESH_INTERVAL_MS = "delivery.repo-refresh-interval-ms"
    const val REPO_REFRESH_ENABLED = "delivery.repo-refresh-enabled"
    const val APPROVAL_THRESHOLD = "delivery.approval-threshold"

    const val JIRA_PROJECT_KEY = "delivery.jira-project-key"
    const val JIRA_READY_STATUS = "delivery.jira-ready-status"
    const val TARGET_REPOS = "delivery.target-repos"
    const val PRIMARY_REPO = "delivery.primary-repo"
    const val GITHUB_ORG = "delivery.github-org"
    const val BASE_BRANCH = "delivery.base-branch"
    const val BRANCH_AI_MARKER = "delivery.branch-ai-marker"

    /** Prefix of a task made in Cruise (`BIMP` makes `BIMP-12`): 2 to 10 capital letters, never the Jira key; unset, derived from the project's key. */
    const val TASK_KEY_PREFIX = "delivery.task-key-prefix"

    /**
     * Where Slack's `/cruise` and Chat's Create task put a new task: `CRUISE` (no Jira issue) or `JIRA_AND_CRUISE` (a Jira
     * issue first). Unset or unreadable is `CRUISE`, and so is `JIRA_AND_CRUISE` without a Jira project ([NewTaskTarget]).
     */
    const val NEW_TASK_TARGET = "delivery.new-task-target"

    /** Whether the project takes open GitHub issues (those with [GITHUB_INTAKE_LABEL] when set) as tasks, polled with the Jira sync; default off. */
    const val GITHUB_INTAKE_ENABLED = "delivery.github-intake-enabled"

    /** Label that puts a GitHub issue in the intake; unset or empty, every open issue. */
    const val GITHUB_INTAKE_LABEL = "delivery.github-intake-label"

    /** JSON object, label to task type (`{"bug": "Bug"}` when unset); the first matching label wins, none matching makes a Task. */
    const val GITHUB_INTAKE_TYPE_LABELS = "delivery.github-intake-type-labels"

    /**
     * Whether a new or changed GitHub issue is taken when the GitHub App's webhook reports it; the poll stays as the safety net.
     * Needs [GITHUB_INTAKE_ENABLED] and [com.synder.cruise.settings.domain.PlatformSettingKeys.GITHUB_APP_WEBHOOK_SECRET]; default off.
     */
    const val GITHUB_INTAKE_WEBHOOKS = "delivery.github-intake-webhooks"

    /** Whether the author of a task with no tracker gets Slack notices where a Jira task would get an issue comment; default on, needs Slack connected. */
    const val SLACK_TASK_NOTICES = "delivery.slack-task-notices"

    /**
     * The project's notifications (JSON): which channels Cruise writes to, its messages — the built-in ones as changed, and the
     * project's own — and the task's Slack channel. Empty: every connected channel, the built-in messages, no Slack channel.
     */
    const val NOTIFICATIONS = "delivery.notifications"
    const val BRANCH_SLUG_MAX = "delivery.branch-slug-max"
    const val JIRA_STATUS_MAP = "delivery.jira-status-map"
    const val JIRA_AI_LABEL = "delivery.jira-ai-label"

    /** Only issues with this Jira label are ingested by the syncs; empty means every issue in the ready status. JIRA_AI_LABEL is the one the portal writes. */
    const val JIRA_SYNC_LABEL = "delivery.jira-sync-label"

    /** Whether npm dependencies are installed in the main clones (repo init and refresh) so sessions inherit node_modules. */
    const val NPM_PROVISION_ENABLED = "delivery.npm-provision-enabled"

    /**
     * Seconds a phase start waits for an npm install in the main clone before its worktree goes without the node_modules
     * warm-up; default 120, 0 never waits.
     */
    const val NODE_MODULES_WARMUP_WAIT_SECONDS = "delivery.node-modules-warmup-wait-seconds"
    const val AUTO_JIRA_TRANSITIONS_ENABLED = "delivery.auto-jira-transitions-enabled"
    const val AUTO_REREQUEST_REVIEWERS_ENABLED = "delivery.auto-rerequest-reviewers-enabled"

    /**
     * JSON array of phases (IMPLEMENT to TEST_RESULT) whose Approve also approves the task's pull requests on GitHub, under
     * the approver's own token; default empty.
     */
    const val GITHUB_APPROVE_PHASES = "delivery.github-approve-phases"

    /**
     * JSON string array of rules for PR review comments that are noise (no session, no phase hold, no reviewer re-request): `login`
     * silences that author, `login: phrase` or `login: p1 + p2` needs every phrase (case-insensitive); login `*` is any author.
     */
    const val REVIEW_COMMENT_NOISE_RULES = "delivery.review-comment-noise-rules"
    const val PHASES_BY_ISSUE_TYPE = "delivery.phases-by-issue-type"

    /** JSON object of customfield ids to values merged into a Jira issue the bot creates, for required create-screen fields. */
    const val JIRA_CREATE_DEFAULTS = "delivery.jira-create-defaults"

    /** JSON object of customfield ids to the prompt heading each is rendered under, in every phase and chat prompt. */
    const val JIRA_CONTEXT_FIELDS = "delivery.jira-context-fields"

    const val QA_BUGFIX_ENABLED = "delivery.qa-bugfix-enabled"
    const val QA_BUGFIX_AUTO_MERGE = "delivery.qa-bugfix-auto-merge"

    /** Auto-fix red CI on any open PR the portal watches. */
    const val PR_FIX_CI = "delivery.pr-fix-ci"

    /** CI-fix sessions one pull request may get in a row before its red build is left to a person; a green build resets the count. */
    const val PR_FIX_CI_MAX_ATTEMPTS = "delivery.pr-fix-ci-max-attempts"

    /** Whether the project's Lead may merge a task's approved pull requests from Cruise, from Review approved until Done; default off. */
    const val PR_MERGE_ENABLED = "delivery.pr-merge-enabled"

    /** How Cruise merges a pull request: `SQUASH` (default), `MERGE` or `REBASE` ([com.synder.cruise.delivery.service.PullRequestMergeSettings]). */
    const val PR_MERGE_METHOD = "delivery.pr-merge-method"

    /** Whether a pull request merged from Cruise has its branch deleted on GitHub afterwards; default off, since QA deploys from the branches. */
    const val PR_MERGE_DELETE_BRANCH = "delivery.pr-merge-delete-branch"

    /**
     * JSON object, project role to the phases a task may be closed as done in by a holder of it (`DEVELOPER`, `QA`, `LEAD`,
     * `PROJECT_MANAGER`, `PRODUCT_OWNER`); unset or empty, nobody but the organization's manager may ([com.synder.cruise.delivery.service.CloseByRole]).
     */
    const val CLOSE_BY_ROLE = "delivery.close-by-role"

    /**
     * Failed review sessions a fix PR tolerates before its unaddressed comments stop preempting the monitor. Never loosens
     * the merge gate (red or pending CI, CHANGES_REQUESTED).
     */
    const val QA_BUGFIX_MAX_REVIEW_ATTEMPTS = "delivery.qa-bugfix-max-review-attempts"
    const val BOT_GITHUB_LOGIN = "delivery.bot-github-login"
    const val BUG_STATUS_MAP = "delivery.bug-status-map"

    /** Whether a bug QA moves back to rework after its fix merged gets a new fix attempt (new `-rN` branch and PR). */
    const val QA_BUGFIX_AUTO_REWORK = "delivery.qa-bugfix-auto-rework"

    /** Jira label of an issue its developer tests: no QA phases, and a non-QA user may press Start QA. Empty: QA and managers only. */
    const val QA_DEV_TESTING_LABEL = "delivery.qa-dev-testing-label"

    /**
     * Address template for the server a Jira "Test server" label (`Stage-12`) stands for, with `{name}` (lower case) and `{number}`.
     * Unset: the card shows the label alone and a QA agent is told the test server application's address.
     */
    const val QA_TEST_SERVER_URL = "delivery.qa-test-server-url"

    const val PR_MAX_FILES_BACKEND = "delivery.pr-max-files-backend"
    const val PR_MAX_LINES_BACKEND = "delivery.pr-max-lines-backend"
    const val PR_MAX_FILES_FRONTEND = "delivery.pr-max-files-frontend"
    const val TDD_REQUIRED = "delivery.tdd-required"

    /**
     * Whether agent sessions write and run tests. Off, code sessions verify with the build and linter only, except the CI-fix
     * session. TDD_REQUIRED means nothing while this is off.
     */
    const val RUN_TESTS_IN_SESSIONS = "delivery.run-tests-in-sessions"

    /**
     * JSON `{ repo -> [github logins] }` requested on entering REVIEW; a repo absent from it gets nobody. Also named per
     * repository in the QA bug-fix prompt.
     */
    const val REPO_REVIEWERS = "delivery.repo-reviewers"

    /** GitHub logins asked on entering REVIEW for a PR touching FRONTEND_PATHS; also the QA rework's fallback when the PR has no reviewers. */
    const val REVIEWERS_FRONTEND = "delivery.reviewers-frontend"

    /**
     * Frontend folder names (`frontend, ui`) or path prefixes (`apps/web`). A PR touching only these asks REVIEWERS_FRONTEND, one
     * touching them and more asks both lists, one touching none asks the repository's reviewers (every PR while this is empty).
     */
    const val FRONTEND_PATHS = "delivery.frontend-paths"

    /** GitHub logins whose approval is not a human one (bots are ordinary `User` accounts, so `type` can't tell). Empty: every approval counts. */
    const val REVIEWERS_BOTS = "delivery.reviewers-bots"

    /**
     * When the early reviewers ([BOT_REVIEWERS_COUNT] bots and, with [ASSIGNEE_REVIEWER_ENABLED], the task's people) are asked:
     * `IMPLEMENT` (default) when Implement opens the PR, or `REVIEW` on entering Review. Any other value reads as `IMPLEMENT`.
     */
    const val EARLY_REVIEWERS_PHASE = "delivery.early-reviewers-phase"

    /** How many of [REVIEWERS_BOTS], picked at random, are asked early on each PR; 0 asks none. Default 2. */
    const val BOT_REVIEWERS_COUNT = "delivery.bot-reviewers-count"

    /** Whether the task's owner and Jira assignee are asked early too; default on. */
    const val ASSIGNEE_REVIEWER_ENABLED = "delivery.assignee-reviewer-enabled"
    const val PR_TITLE_FORMAT = "delivery.pr-title-format"
    const val MAX_HANDOFF_DOC_CHARS = "delivery.max-handoff-doc-chars"

    /** JSON `{ phaseKey -> { provider, model } }`; empty runs every phase on Claude's default. */
    const val MODELS_BY_PHASE = "delivery.models-by-phase"

    /** JSON `{ providerId -> { method } }` with method `apiKey` or `subscription`. */
    const val ENGINE_AUTH = "delivery.engine-auth"
    const val CODEX_BINARY = "delivery.codex-binary"
    const val GEMINI_BINARY = "delivery.gemini-binary"

    /**
     * JSON array of model names Model per phase offers for each engine. Suggestions only: any name is accepted, empty runs
     * the CLI's default ([EngineModels]).
     */
    const val CLAUDE_MODELS = "delivery.claude-models"
    const val CODEX_MODELS = "delivery.codex-models"
    const val GEMINI_MODELS = "delivery.gemini-models"

    const val PHASE_WATCHDOG_ENABLED = "delivery.phase-watchdog-enabled"
    const val PHASE_IDLE_TIMEOUT_MS = "delivery.phase-idle-timeout-ms"
    const val PHASE_WATCHDOG_INTERVAL_MS = "delivery.phase-watchdog-interval-ms"
    const val PHASE_WATCHDOG_MAX_RESTARTS = "delivery.phase-watchdog-max-restarts"

    /**
     * Minutes one agent session may run however much it prints, counted from each start (a watchdog or portal restart resets it).
     * At the limit it is stopped with its process tree and ends as failed, not restarted. Default 240; 0 for no limit.
     */
    const val SESSION_MAX_MINUTES = "delivery.session-max-minutes"

    /**
     * Whether every agent CLI the portal starts runs in its own bubblewrap sandbox: `off` (default, also when saved empty) or `on`.
     * On is fail-closed: where bwrap cannot run, such runs are refused with the reason and none starts unsandboxed.
     */
    const val SESSION_SANDBOX = "delivery.session-sandbox"

    /**
     * Minutes a phase start may spend preparing (Jira, workspaces, documents) before the watchdog fails it and frees its
     * slot, even if its worker hasn't returned. Default 30; below 1 reads as 30.
     */
    const val PHASE_START_MAX_PREPARE_MINUTES = "delivery.phase-start-max-prepare-minutes"

    /** Crash-loop guard: how many times a still-RUNNING phase is auto-resumed after a server restart before it is marked FAILED. */
    const val RECONCILE_MAX_RESUMES = "delivery.reconcile-max-resumes"

    /**
     * JSON array of regexes for what a Claude run prints when its subscription's credit or usage ran out, matched against the CLI's
     * own lines (ClaudeCreditWatch). A match pauses every project on that subscription until a manager resumes it or
     * [CLAUDE_PAUSE_RETRY_MINUTES] pass. Empty or unset: never paused.
     */
    const val CLAUDE_CREDIT_EXHAUSTED_PATTERNS = "delivery.claude-credit-exhausted-patterns"

    /**
     * JSON array of regexes for an API-key run's output when the API refused the key, matched like
     * [CLAUDE_CREDIT_EXHAUSTED_PATTERNS]. A match pauses every project on that key until replaced or resumed.
     */
    const val CLAUDE_INVALID_KEY_PATTERNS = "delivery.claude-invalid-key-patterns"

    /**
     * JSON array of regexes for an API-key run's output when the CLI gave up retrying a rate limit or overload (never a
     * retry still under way). A match pauses the key's projects for [CLAUDE_PAUSE_RETRY_MINUTES].
     */
    const val CLAUDE_RATE_LIMIT_PATTERNS = "delivery.claude-rate-limit-patterns"

    /**
     * JSON array of regexes for a subscription run's output when the API refused the token (bad, cut short, revoked, expired),
     * matched against the CLI's own error reports, never a retry under way. A match pauses every project on that token until replaced or resumed.
     */
    const val CLAUDE_INVALID_TOKEN_PATTERNS = "delivery.claude-invalid-token-patterns"

    /**
     * JSON array of regexes for what a Gemini run prints when a quota is reached, matched against the CLI's lines and error events
     * (GeminiQuotaPatterns). Pauses nothing, since the CLI retries; it only shapes the portal's wording in the session log and a
     * chat's "no reply" note. Empty or unset: no line is taken as a quota's.
     */
    const val GEMINI_QUOTA_PATTERNS = "delivery.gemini-quota-patterns"

    /**
     * Minutes a pause lasts when the CLI gave no reset time (ClaudeCreditPauses); then runs resume and re-pause if still
     * limited. Whole number 0 to 10080; 0 waits for a manager. Platform row: 60.
     */
    const val CLAUDE_PAUSE_RETRY_MINUTES = "delivery.claude-pause-retry-minutes"

    /**
     * The `org.gradle.jvmargs` line every agent build runs under (it follows the box, since the daemon shares the portal's
     * memory cgroup); `off` lets each repository's gradle.properties decide.
     */
    const val AGENT_GRADLE_JVM_ARGS = "delivery.agent-gradle-jvm-args"

    /**
     * The most heap any JVM an agent build forks may take (compilers, tests, exec); lowers a repository's ask, never raises
     * it. `off` keeps repositories' own sizes.
     */
    const val AGENT_GRADLE_FORK_MAX_HEAP = "delivery.agent-gradle-fork-max-heap"

    /** Max heap for CodeNarc in agent builds, which checks sources without compiling them; `off` keeps the repository's configuration. */
    const val AGENT_CODENARC_HEAP = "delivery.agent-codenarc-heap"

    /** Who executes IMPLEMENT (and its reworks): "local" (default) or "external". */
    const val IMPLEMENT_EXECUTOR = "delivery.implement-executor"

    /** Who executes RESEARCH, DESIGN and PLAN: "local" (default) or "external". */
    const val ANALYST_EXECUTOR = "delivery.analyst-executor"

    /** Minutes a QA hand-over waits for the external agent it was handed to before a local session does it. */
    const val QA_HANDOVER_AGENT_WAIT_MINUTES = "delivery.qa-handover-agent-wait-minutes"

    /** Whether approving Review writes the QA hand-over fields to Jira before the task moves on. Missing = off. */
    const val QA_HANDOVER_ENABLED = "delivery.qa-handover-enabled"

    /** The Jira custom field a QA hand-over writes Notes for QA into (`customfield_N`), or `off`. */
    const val QA_HANDOVER_NOTES_FIELD = "delivery.qa-handover-notes-field"

    /** The Jira custom field a QA hand-over writes Migration config into (`customfield_N`), or `off`. */
    const val QA_HANDOVER_MIGRATION_FIELD = "delivery.qa-handover-migration-field"

    /** What an external QA agent's verdict does: "advisory" (default) or "auto-approve-on-pass". */
    const val QA_AGENT_RESOLUTION_MODE = "delivery.qa-agent-resolution-mode"

    /** How many questions a QA agent may ask on one task before the next one is treated as NEED_HUMAN. */
    const val QA_CLARIFICATION_MAX_ROUNDS = "delivery.qa-clarification-max-rounds"

    /** After how many minutes without a heartbeat a QA agent at work is shown as silent on the task's card (30 by default). */
    const val QA_AGENT_SILENCE_MINUTES = "delivery.qa-agent-silence-minutes"

    /**
     * How many review rounds a pull request may have before Cruise stops and waits for a person — a round being a reviewer's
     * questions, then the answer of Cruise or of the account that opened it. A person letting Cruise go on gives it as many
     * again. Default 10.
     */
    const val REVIEW_ROUNDS_MAX = "delivery.review-rounds-max"

    /**
     * How long, in minutes from the start of Review, Cruise waits for the review bots it asked on a task's pull requests — and
     * for its answers to them — before the task's Jira issue moves to the status named for the bots being done anyway
     * (`delivery.jira-status-map`'s `reviewBotsDone`). 0 waits for nothing. Default 120.
     */
    const val REVIEW_BOTS_WAIT_MINUTES = "delivery.review-bots-wait-minutes"

    /**
     * Whether a task's Jira issue with no assignee gets, after Implement's result, the reviewer the implement agent recommended
     * first — found as a member of the project by their GitHub account, then in Jira by their email. Default off.
     */
    const val ASSIGN_RECOMMENDED_REVIEWER = "delivery.assign-recommended-reviewer"

    /**
     * By how much, in percent, a pull request may change more files than its baseline — those of the moment Implement was
     * approved — before Cruise stops the task for a person; the files [PR_GROWTH_UNCOUNTED_PATHS] leaves out are not
     * counted. Default 50: growth of more than half stops it.
     */
    const val PR_GROWTH_MAX_PERCENT = "delivery.pr-growth-max-percent"

    /**
     * The files a pull request's growth leaves out — lock files, generated code, migrations: whatever grows with a change
     * rather than with its scope — as a JSON array of patterns. Empty: every file counts. The code knows no pattern: an
     * organization starts with the usual ones from the new-organization template, and its projects follow its list until
     * one sets its own.
     */
    const val PR_GROWTH_UNCOUNTED_PATHS = "delivery.pr-growth-uncounted-paths"

    /** Whether a task moved to Rework in Jira goes back to IMPLEMENT with whatever explains the move. */
    const val REWORK_TRIAGE_ENABLED = "delivery.rework-triage-enabled"

    /** Minutes either side of the move to Rework within which a comment counts as explaining it. */
    const val REWORK_EVIDENCE_WINDOW_MINUTES = "delivery.rework-evidence-window-minutes"

    /** Minutes a claimed external execution may live without a heartbeat before it is requeued. */
    const val EXTERNAL_LEASE_MINUTES = "delivery.external-lease-minutes"

    /**
     * How many times in a row an external run may let its lease lapse without a result: at this count it is not queued
     * again and its phase is stopped with the reason. At least 1.
     */
    const val EXTERNAL_LEASE_EXPIRY_LIMIT = "delivery.external-lease-expiry-limit"

    /** JSON array of `S3`, `LOCAL`, `GITHUB`; every selected target gets a copy. Unset means `["LOCAL"]`, the portal's own folder. */
    const val DOC_STORAGE_TARGETS = "delivery.doc-storage-targets"

    /** S3 access key. ENCRYPTED — read it through `CredentialResolver.resolveOrNull`, never the settings resolver. */
    const val S3_ACCESS_KEY = "delivery.s3.access-key"

    /** S3 secret key. ENCRYPTED — read it through `CredentialResolver.resolveOrNull`, never the settings resolver. */
    const val S3_SECRET_KEY = "delivery.s3.secret-key"

    const val S3_REGION = "delivery.s3.region"

    const val S3_BUCKET = "delivery.s3.bucket"

    /** The key prefix every document sits under: `{folder}/{issueKey}/{repo}/{fileName}`. */
    const val S3_FOLDER = "delivery.s3.folder"

    /** Key of the live project the organization's Slack app tasks go to; empty or not live falls back to its oldest live project. */
    const val SLACK_PROJECT = "slack.project"
}
