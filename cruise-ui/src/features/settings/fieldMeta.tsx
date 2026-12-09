import type { ReactNode } from "react";

/*
 * What the settings pages say about each key — its name, its help, its placeholder, the choices of a multi-select —
 * and about each group of keys: the connections' cards, the old Delivery AI Flow groups, the source connectors. Moved
 * here word for word from the Settings page and the Sources tab; [keyText] is how a page asks for a key's words.
 */

// ---- Connection fields (the old General tab) -----------------------------
export type InputType = "text" | "password" | "email" | "multiselect";

/** Options for a `multiselect` field, in display order. Ignored by every other type. */
export interface MultiselectOption {
  value: string;
  label: string;
  hint: string;
}

export interface FieldMeta {
  label: string;
  type: InputType;
  description: string;
  placeholder?: string;
  helpText?: ReactNode;
  /** `multiselect` only: the choices, stored as a JSON array of their `value`s. */
  options?: MultiselectOption[];
}

export const FIELD_META: Record<string, FieldMeta> = {
  // Jira
  JIRA_URL: {
    label: "Base URL",
    type: "text",
    description: "Jira base URL (e.g. https://your-org.atlassian.net) — used for API calls and issue links",
    placeholder: "https://your-org.atlassian.net",
    helpText: "The portal calls this host and builds every issue link from it. No trailing slash needed.",
  },
  JIRA_EMAIL: {
    label: "Service Account Email",
    type: "email",
    description: "Jira service account email (used as username for Basic Auth with API token)",
    placeholder: "service@example.com",
    helpText: "Email used as the Basic Auth username when hitting Jira with the API token below.",
  },
  JIRA_TOKEN: {
    label: "API Token",
    type: "password",
    description: "Jira API authentication token",
    placeholder: "Paste Jira API token",
    helpText: (
      <>
        Generate at{" "}
        <a href="https://id.atlassian.com/manage-profile/security/api-tokens" target="_blank" rel="noopener noreferrer" className="text-blue-500 hover:underline">
          id.atlassian.com/manage-profile/security/api-tokens
        </a>
        .
      </>
    ),
  },

  // GitHub
  GITHUB_TOKEN: {
    label: "Personal Access Token",
    type: "password",
    description: "GitHub personal access token",
    placeholder: "ghp_...",
    helpText: (
      <>
        Needs <code className="bg-gray-100 px-1 rounded">repo</code> scope. Generate at{" "}
        <a href="https://github.com/settings/tokens" target="_blank" rel="noopener noreferrer" className="text-blue-500 hover:underline">
          github.com/settings/tokens
        </a>
        .
      </>
    ),
  },

  // CircleCI
  CIRCLECI_TOKEN: {
    label: "API Token",
    type: "password",
    description: "CircleCI API token",
    placeholder: "CCIPAT_...",
    helpText: (
      <>
        Generate at{" "}
        <a href="https://app.circleci.com/settings/user/tokens" target="_blank" rel="noopener noreferrer" className="text-blue-500 hover:underline">
          app.circleci.com/settings/user/tokens
        </a>
        .
      </>
    ),
  },

  // Figma
  FIGMA_TOKEN: {
    label: "Personal Access Token",
    type: "password",
    description: "Figma token used to read the designs a ticket links to",
    placeholder: "figd_...",
    helpText: (
      <>
        Generate at{" "}
        <a href="https://www.figma.com/developers/api#access-tokens" target="_blank" rel="noopener noreferrer" className="text-blue-500 hover:underline">
          figma.com → Settings → Personal access tokens
        </a>
        , with file read access. The token's own account must be able to open the files — Figma answers 404,
        not 403, for a file outside its teams.
      </>
    ),
  },

  // Slack
  SLACK_TOKEN: {
    label: "Bot Token",
    type: "password",
    description: "Slack Bot OAuth token",
    placeholder: "xoxb-...",
    helpText: "Slack Bot OAuth token used by the portal to post messages and DMs.",
  },
  SLACK_SIGNING_SECRET: {
    label: "Signing Secret",
    type: "password",
    description: "Slack app signing secret (verifies incoming requests from Slack)",
    placeholder: "Slack app Signing Secret",
    helpText: "From your Slack app → Basic Information → App Credentials → Signing Secret. Required — without it slash commands fail with 401.",
  },
  "slack.project": {
    label: "Project",
    type: "text",
    description: "Key of the project Slack's tasks go to. Empty: the organization's first project.",
    placeholder: "e.g. backend",
    helpText: "The Cruise project key (lowercase) — not the Jira key.",
  },

  // AI engines (non-Claude)
  OPENAI_API_KEY: {
    label: "OpenAI API Key",
    type: "password",
    description: "OpenAI API key for the Codex engine",
    placeholder: "sk-...",
    helpText: "Used when a phase runs on OpenAI/Codex with auth = API key.",
  },
  GEMINI_API_KEY: {
    label: "Gemini API Key",
    type: "password",
    description: "Google Gemini API key for the Gemini engine",
    placeholder: "AIza...",
    helpText: "Used when a phase runs on Google/Gemini with auth = API key.",
  },

  // The Claude subscription
  CLAUDE_CODE_OAUTH_TOKEN: {
    label: "Claude token",
    type: "password",
    description: "OAuth token every Claude run of the organization's projects signs in with",
    placeholder: "sk-ant-oat01-...",
    helpText: "Make one with `claude setup-token` while signed in to the owner's Claude account (valid about a year). Sessions use the owner's Claude plan and its usage limits. A project may use its own token: Override in its settings.",
  },
  CLAUDE_SUBSCRIPTION_OWNER: {
    label: "Subscription owner",
    type: "text",
    description: "Whose Claude account the token belongs to — whose Claude plan the sessions use",
    placeholder: "Alex Morgan",
  },
  // Claude by an Anthropic API key: used instead of the token where Engine auth sets Claude to API key.
  ANTHROPIC_API_KEY: {
    label: "Anthropic API key",
    type: "password",
    description: "Anthropic API key Claude runs by where a project's Engine auth sets Claude to API key",
    placeholder: "sk-ant-api03-...",
    helpText:
      "Make one in the Claude Console (platform.claude.com). Used instead of the token — never beside it — where Defaults for projects or a project's Engine auth sets Claude to API key; the key's own credit and rate limits apply. A project may use its own key: Override in its settings.",
  },

  // Test Server: the application that manages the organization's test servers
  TEST_SERVER_BASE_URL: {
    label: "App URL",
    type: "text",
    description: "Base URL of the application that manages the test servers",
    placeholder: "https://qa-app.example.com",
    helpText: "The portal signs in to this application and calls the two paths below: one to see its servers, one to start a deploy.",
  },
  TEST_SERVER_EMAIL: {
    label: "QA User Email",
    type: "email",
    description: "Email of the QA app user the portal logs in as",
    placeholder: "qa@example.com",
  },
  TEST_SERVER_PASSWORD: {
    label: "QA User Password",
    type: "password",
    description: "Password of the QA app user (stored encrypted)",
    placeholder: "Paste the QA user password",
  },
  TEST_SERVER_STATUS_PATH: {
    label: "Status path",
    type: "text",
    description: "Path of the call that reports the application's servers",
    placeholder: "/api/test-servers/status",
    helpText: "A path on the application, starting with /. The portal reads the free servers and the one a task is deployed on from its answer.",
  },
  TEST_SERVER_START_PATH: {
    label: "Start path",
    type: "text",
    description: "Path of the call that starts a deploy",
    placeholder: "/api/test-servers/start",
    helpText: "A path on the application, starting with /. Start QA posts the issue's key there, and the server's number when one was picked.",
  },
  TEST_SERVER_NUMBER_FIELD: {
    label: "Server number field",
    type: "text",
    description: "Name of the field the start call carries a server's number in",
    placeholder: "serverNumber",
    helpText: "The JSON field the application reads the picked server's number from.",
  },
  // Source connectors that are off until their connector turns them on
  CONFLUENCE_EMAIL: {
    label: "Account Email",
    type: "email",
    description: "The email of the account the Confluence connector reads as — the username of its Basic auth.",
    placeholder: "service@example.com",
  },
  CONFLUENCE_TOKEN: {
    label: "API Token",
    type: "password",
    description: "The Confluence connector's API token: read-only (read:page:confluence, read:attachment:confluence), never the Jira one.",
    placeholder: "Paste a read-only Confluence API token",
    helpText: "A token with scopes is accepted only through Atlassian's gateway: point apiUrl in the Confluence connector at https://api.atlassian.com/ex/confluence/<cloudId>.",
  },
  DATA_API_TOKEN: {
    label: "API Token",
    type: "password",
    description: "The data API connector's token, sent as a bearer token: one that reads the API and nothing else.",
    placeholder: "Paste the API token",
  },
  CLOUDWATCH_ACCESS_KEY_ID: {
    label: "Access key",
    type: "password",
    description: "The AWS access key id the CloudWatch Logs connector queries with.",
    placeholder: "AKIA…",
    helpText: "Allowed logs:StartQuery, logs:GetQueryResults and logs:StopQuery on the connector's log groups — nothing else.",
  },
  CLOUDWATCH_SECRET_ACCESS_KEY: {
    label: "Secret key",
    type: "password",
    description: "The AWS secret access key of the CloudWatch Logs connector.",
  },
  // Files — where phase documents are kept
  "delivery.doc-storage-targets": {
    label: "Store documents in",
    type: "multiselect",
    description: "Where a phase document or a bug fix's report is kept. Every selected target gets a copy.",
    options: [
      { value: "S3", label: "S3 Storage", hint: "An object per document in the bucket below. Survives anything on this machine." },
      { value: "LOCAL", label: "Local System", hint: "A folder the portal owns on this server. Outlives the task's worktree, needs no external service." },
      { value: "GITHUB", label: "GitHub repository", hint: "Committed to the branch — a fix report to its fix branch — so it rides into the pull request a reviewer reads." },
    ],
    helpText: "Selecting more than one keeps a copy in each. Reads prefer S3, then the local folder, then the branch. With nothing chosen, documents stay in Local System: nothing is committed to a branch or sent to a bucket unless you pick it here. A project may choose its own in its settings.",
  },
  "delivery.s3.access-key": {
    label: "Access key",
    type: "password",
    description: "AWS access key id used to store phase documents.",
    placeholder: "AKIA…",
  },
  "delivery.s3.secret-key": {
    label: "Secret key",
    type: "password",
    description: "AWS secret access key used to store phase documents.",
  },
  "delivery.s3.region": {
    label: "Region",
    type: "text",
    description: "AWS region of the bucket.",
    placeholder: "us-west-2",
  },
  "delivery.s3.bucket": {
    label: "Bucket",
    type: "text",
    description: "Bucket the documents are stored in. The portal does not create it.",
    placeholder: "cruise-documents",
  },
  "delivery.s3.folder": {
    label: "Folder",
    type: "text",
    description: "Key prefix every document sits under: {folder}/{issueKey}/{repo}/{fileName}.",
    placeholder: "delivery-docs",
  },
};

// ---- Connection cards (the old General tab) -------------------------------

export interface IntegrationMeta {
  id: string; // backend integration name for health endpoint
  title: string;
  description: string;
}

export const INTEGRATIONS: IntegrationMeta[] = [
  {
    id: "jira",
    title: "Jira",
    description: "The service account Cruise works in Jira as: connected with Atlassian, or its address, email and API token.",
  },
  {
    id: "github",
    title: "GitHub",
    description: "Service account token for repo reads, PR management, and config file updates.",
  },
  {
    id: "circleci",
    title: "CircleCI",
    description: "Reads what failed on a pull request's CircleCI build — the failed jobs and tests — for the CI-fix session (Auto-fix failing CI on PRs).",
  },
  {
    id: "figma",
    title: "Figma",
    description: "Reads the mock-ups a ticket links to — the frames as images and as an exact layer outline — into every agent's context.",
  },
  {
    id: "confluence",
    title: "Confluence",
    description: "The account the Confluence connector reads the pages a ticket links to as. Off until its connector is enabled.",
  },
  {
    id: "data-api",
    title: "Data API",
    description: "The token the data API connector reads the organization's own data with, by the recipes of its connector. Off until the connector is enabled.",
  },
  {
    id: "cloudwatch",
    title: "CloudWatch Logs",
    description: "The AWS keys the CloudWatch Logs connector queries log lines with. Off until its connector is enabled.",
  },
  {
    id: "slack",
    title: "Slack",
    description: "Bot token + signing secret for the Slack task-intake (/cruise) command.",
  },
  {
    id: "test-server",
    title: "Test Server",
    description: "The application that manages your test servers: the portal signs in to it for the servers' live status and to deploy a task when QA starts.",
  },
  {
    id: "files",
    title: "Files",
    description: "Where the portal keeps each phase's document — research, design, plan, implement, review and the QA reports — and each bug fix's report.",
  },
];

// AI Engine API: what the organization's agent sessions sign in with — Claude's credentials (their own cards on the page)
// and the other engines' API keys — with no connection test (none is defined for them).
export const AI_ENGINES_INTEGRATION: IntegrationMeta = {
  id: "ai-engines",
  title: "AI Engine API",
  description: "What the organization's agent sessions sign in with, every AI engine's. One engine is enough.",
};

// Claude: a connection of its own, with no connection test (a check would use some of the owner's Claude usage, or the key's credit).
export const CLAUDE_SUBSCRIPTION_INTEGRATION: IntegrationMeta = {
  id: "claude",
  title: "Claude",
  description:
    "What every Claude session, chat reply and summary of the organization's projects signs in with: the subscription's token — whose Claude plan and usage limits it draws on — or, where Engine auth sets Claude to API key, the Anthropic API key. One of them, never both.",
};

// ---- The old Delivery AI Flow tab's fields and groups -----------------------

export type DeliveryInputType = "text" | "number" | "toggle" | "json";

export interface DeliveryFieldMeta {
  label: string;
  type: DeliveryInputType;
  placeholder?: string;
  /** The smallest value a number field accepts — the form refuses to save less. */
  min?: number;
  /** Optional help text shown under the field (overrides the DB description). */
  help?: string;
}

export const DELIVERY_FIELDS: { key: string; meta: DeliveryFieldMeta }[] = [
  // Execution
  { key: "delivery.max-concurrent-sessions", meta: { label: "Max concurrent sessions", type: "number", help: "The most agent sessions this server runs at once, every organization's together: phases, review rounds, CI fixes, merges, bug fixes, QA hand-overs. An organization's own limit (Platform admin → Organizations → the organization → Concurrent sessions) holds within it: a new organization has 1, and one given none of its own has the server's alone. Default 2." } },
  { key: "delivery.max-turns-per-phase", meta: { label: "Max turns per phase", type: "number", help: "How many turns an agent session may take in one phase before it stops; raise it for long implementations. Built-in default 100; new organizations start with 200." } },
  { key: "delivery.auto-start-enabled", meta: { label: "Auto-start ingested tasks", type: "toggle" } },
  { key: "delivery.new-tasks-run-with-skills", meta: { label: "New tasks run with skills", type: "toggle", help: "On (default): every new task runs its Research, Design, Plan and Implement phases with the skills this project gives them in Phases & skills; a phase with none runs as it always has. Off: a new task runs every phase without skills, and its card turns them on phase by phase. A task already made keeps what it has. Skills reach Claude Code sessions only." } },
  { key: "delivery.claude-binary", meta: { label: "Claude binary", type: "text" } },
  { key: "delivery.repos-base-path", meta: { label: "Repos base path", type: "text" } },
  { key: "delivery.agent-gradle-jvm-args", meta: { label: "Gradle memory for agent builds", type: "text", placeholder: "-Dfile.encoding=UTF-8 -Xmx1024m -XX:MaxMetaspaceSize=384m", help: "The org.gradle.jvmargs line every agent build's Gradle daemon runs under. It overrides each repository's own gradle.properties, because a session's build shares the portal's memory cgroup. The daemon needs about 1 GB; the JVMs a build forks have their own limit below. Keep -Dfile.encoding=UTF-8. Set to \"off\" to hand builds back to each repository's own settings." } },
  { key: "delivery.agent-gradle-fork-max-heap", meta: { label: "Heap limit for forked build JVMs", type: "text", placeholder: "4g", help: "The most heap any JVM an agent build forks may take: the Groovy and Java compilers, tests, exec. It lowers what a repository asks for (core's compiler asks for 6g), never raises it, and leaves a JVM the repository does not size alone. core's main compile needs 4g; its test sources need more than an 8 GB server can give, so core sessions leave tests to CI. A size like 4g or 3584m; \"off\" leaves each repository's own sizes." } },
  { key: "delivery.agent-codenarc-heap", meta: { label: "CodeNarc heap (no compile)", type: "text", placeholder: "2g", help: "CodeNarc in agent builds checks the sources without compiling them first, in at most this heap. As core configures it, CodeNarc compiles the whole project first, which does not fit on the server; every rule core enables works on the sources alone, so the result matches CI's. A size like 2g; \"off\" runs CodeNarc as the repository configures it." } },
  { key: "delivery.npm-provision-enabled", meta: { label: "Install npm dependencies in clones", type: "toggle", help: "Keep every front end's node_modules installed in the main clones (on repository init and the scheduled refresh, including front ends in subdirectories like accounting/frontend), so each session's worktree is hardlink-warmed from them. Without it an agent has no eslint/tsc and cannot run lint or type checks. Installs only when the tree is missing/incomplete or the lockfile changed." } },
  { key: "delivery.node-modules-warmup-wait-seconds", meta: { label: "node_modules warm-up wait (s)", type: "number", placeholder: "120", min: 0, help: "Seconds a phase start waits for an npm install under way in the main clone before its new worktree starts without node_modules hardlinked from that clone. The agent then installs its own: slower, but the start, its task and its session slot are not held for the rest of the install. 0 = never wait. Default 120." } },
  { key: "delivery.git-timeout-minutes", meta: { label: "Git command timeout (min)", type: "number", placeholder: "15", min: 1, help: "Minutes any git command the portal runs (a fetch, a worktree add, a clone) may take before it is stopped and reported as failed. A command stopped mid-way can leave a lock file in the repository; its error says where to look. Default 15. A first clone of a very large repository is the one command that may need more." } },
  { key: "delivery.http-connect-timeout-seconds", meta: { label: "Integration connect timeout (s)", type: "number", placeholder: "10", min: 1, help: "Seconds a request to Jira, GitHub, Figma, CircleCI or the QA deploy app may take to open its connection before it fails, and is retried where that call retries. Applies from the next request on, no restart. Default 10." } },
  { key: "delivery.http-read-timeout-seconds", meta: { label: "Integration response timeout (s)", type: "number", placeholder: "120", min: 1, help: "Seconds a request to Jira, GitHub, Figma, CircleCI or the QA deploy app may wait for its whole answer before it fails, so a service that takes the connection and never answers cannot hold a phase start and its session slot. Retried where that call retries. Applies from the next request on, no restart. Default 120." } },
  { key: "delivery.phase-start-max-prepare-minutes", meta: { label: "Max phase start preparation (min)", type: "number", placeholder: "30", min: 1, help: "Minutes a phase start may spend being prepared (Jira, the workspaces, the documents) before its session runs. A phase start still preparing after this long is failed by the watchdog and its session slot is given back, so a start stuck in a hung call or a lock cannot hold the slot until a restart. Checked on each watchdog pass while Idle-watchdog auto-restart (Watchdog, below) is on. Default 30." } },
  { key: "delivery.implement-executor", meta: { label: "Implement executor", type: "text", help: "Who runs the IMPLEMENT phase (and its review reworks) of every task whose card does not choose. Local — a Claude session on this server. Any external agent — the work is queued for whichever agent machine claims it first through the agent API. A named agent — only that agent may take it; if it is later disabled or stops serving IMPLEMENT, any agent takes the work instead. Left empty: Local for an organization with local sessions, External for one without. Agents and their tokens are managed on the Agents tab." } },
  { key: "delivery.analyst-executor", meta: { label: "Analyst executor", type: "text", help: "Who runs the analysis phases — Research, Design and Plan — of every task whose card does not choose. Local — a Claude session on this server. Any external agent — each phase is queued for whichever analyst agent claims it first; the portal writes and commits the phase document it returns. A named agent — only that agent may take them; the three phases move together, so only agents enabled for all three are listed. Left empty: Local for an organization with local sessions, External for one without. Agents and their tokens are managed on the Agents tab." } },
  { key: "delivery.external-lease-minutes", meta: { label: "External lease (min)", type: "number", help: "Minutes a claimed external execution may run without a heartbeat before it is abandoned and re-queued. The lease is the external watchdog. Default 120." } },
  { key: "delivery.external-lease-expiry-limit", meta: { label: "External lease expiries in a row", type: "number", min: 1, help: "How many times in a row a claimed external execution may let its lease lapse without a result. At this count it is not re-queued: its phase is stopped as Failed, with the reason in the log, so an agent that keeps dying on a task does not take it again every lease. Retry starts the count again. Default 3." } },
  { key: "delivery.qa-agent-resolution-mode", meta: { label: "QA agent verdict", type: "text", placeholder: "advisory", help: "What an external QA agent's verdict does. \"advisory\" (default): it is recorded, commented on the Jira issue and shown on the card, and a person approves the QA phase exactly as before. \"auto-approve-on-pass\": a PASSED verdict also closes the task, as if that person had pressed Approve. A FAILED verdict never closes or rejects anything in either mode. Two more verdicts behave the same in both modes: NEED_HUMAN hands the task to people (Test result is dropped, the sync label is removed from the issue, and the task closes by itself when Jira reaches the done status); NEED_CLARIFICATION posts the agent's question on the issue and waits for a human comment." } },
  { key: "delivery.qa-clarification-max-rounds", meta: { label: "QA clarification rounds", type: "number", help: "How many times a QA agent may ask a question (NEED_CLARIFICATION) on one task. Each question is posted on the Jira issue and the task waits for a human comment; the question past this limit is treated as NEED_HUMAN and the task is handed to people. Default 3." } },
  { key: "delivery.qa-agent-silence-minutes", meta: { label: "QA agent silence (min)", type: "number", min: 1, help: "After how many minutes without a heartbeat a QA agent at work on a task is shown as silent on its card: how long it has been silent and its last note, instead of \"testing\". Once the task is handed to people the card no longer looks at the agent. Default 30." } },
  // Scheduling
  { key: "delivery.queue-poll-interval-ms", meta: { label: "Queue poll interval (min)", type: "number", help: "How often the queue is polled for work, in minutes." } },
  { key: "delivery.review-check-interval-ms", meta: { label: "Review check interval (min)", type: "number", help: "How often open PRs are checked for review activity, in minutes." } },
  { key: "delivery.jira-sync-interval-ms", meta: { label: "Sources sync interval (min)", type: "number", help: "How often the sources are polled, in minutes: Jira for ready issues, and GitHub for labelled issues in projects that take them. One interval for both." } },
  { key: "delivery.jira-sync-enabled", meta: { label: "Scheduled Jira sync", type: "toggle", help: "Off: Jira is not polled on schedule, and with it the tasks' Jira statuses are not refreshed and the QA bug-fix scan and rework triage do not run. Sync sources still takes Jira by hand. GitHub issues have their own switch (GitHub Issues)." } },
  // Jira & Targeting
  { key: "delivery.jira-project-key", meta: { label: "Jira project key", type: "text" } },
  { key: "delivery.jira-ready-status", meta: { label: "Jira ready status", type: "text" } },
  { key: "delivery.jira-sync-label", meta: { label: "Jira sync label", type: "text", placeholder: "AI", help: "Only issues carrying this Jira label are picked up by Sync sources and the scheduled sync — how the board marks work for the AI pipeline. Leave empty to sync every issue in the ready status. Not the same as \"Jira AI label\" below, which the portal adds to an issue when work starts." } },
  // The toggle and the map are one setting in two halves: the map says which status to set at each
  // milestone, the toggle decides whether the portal sets any of them at all. Kept adjacent on purpose.
  { key: "delivery.auto-jira-transitions-enabled", meta: { label: "Auto Jira transitions", type: "toggle", help: "Master switch for every Jira status the portal sets by itself, plus the AI label it adds when work starts. Off: the portal never moves an issue and the status map below is not applied — you move tickets yourself." } },
  { key: "delivery.jira-status-map", meta: { label: "Jira status map", type: "json" } },
  {
    key: "delivery.assign-recommended-reviewer",
    meta: {
      label: "Assignee from the recommended reviewer",
      type: "toggle",
      help: "After Implement's result, an issue with no assignee gets the reviewer the implement agent recommended first — the member of the project with that GitHub account, found in Jira by their email — and a comment saying why. Nobody is guessed: a link not found is a line in the task's log. Only the issue's assignee changes; the task's owner in Cruise stays. Cruise's Jira account needs Assign issues and Browse users and groups.",
    },
  },
  { key: "delivery.phases-by-issue-type", meta: { label: "Phases per issue type", type: "json" } },
  { key: "delivery.jira-create-defaults", meta: { label: "Jira create defaults", type: "json", help: "JSON keyed by Jira customfield id, applied when the bot creates issues (e.g. Slack) and rendered in a chat's \"Create task\" popup. Each value is a descriptor {\"label\": \"...\", \"type\": \"text|number|select|repos\", \"required\": true, \"options\": [\"...\"], \"default\": ...}. type \"repos\" is a multi-select pre-filled from the chat's repositories. A bare value (e.g. 1 or {\"value\":\"Medium\"}) is still accepted as that field's default. Example: {\"customfield_10000\": {\"label\": \"Score\", \"type\": \"number\", \"required\": true}, \"customfield_10001\": {\"label\": \"Team Effort\", \"type\": \"select\", \"required\": true, \"options\": [\"Low\",\"Medium\",\"High\"]}}" } },
  { key: "delivery.jira-context-fields", meta: { label: "Extra Jira context fields", type: "json", help: "Extra issue fields the agent reads on every phase and chat — the issue view's other tabs (e.g. Technical details) are just fields. JSON: customfield id → heading in the prompt, e.g. {\"customfield_10000\": \"Technical details\"}. Find ids in the Jira fields inspector below or via /rest/api/3/issue/KEY?expand=names." } },
  { key: "delivery.jira-ai-label", meta: { label: "Jira AI label", type: "text", help: "Label put on a Jira issue when work on it starts. Leave empty to add none." } },
  { key: "delivery.target-repos", meta: { label: "Target repos", type: "json", help: "The repositories this project's tasks may work on, a JSON array of names such as [\"api\", \"web\"]. None until it is set: Initialize repositories clones them, and a task picks its own among them." } },
  { key: "delivery.primary-repo", meta: { label: "Primary repo", type: "text", help: "The repository a task's phases run first — the others follow in alphabetical order — and whose branch keeps the phase documents. Required: no phase starts until it is set." } },
  { key: "delivery.github-org", meta: { label: "GitHub org", type: "text" } },
  { key: "delivery.base-branch", meta: { label: "Base branch", type: "text", placeholder: "e.g. main", help: "The branch every task branch starts from and every pull request goes to, in each of the project's repositories — main, master, develop. Required: no phase starts until it is set." } },
  { key: "delivery.branch-ai-marker", meta: { label: "Branch AI marker", type: "text" } },
  {
    key: "delivery.task-key-prefix",
    meta: {
      label: "Task key prefix",
      type: "text",
      
      help: "The letters in front of the number of a task made in Cruise: BIMP makes BIMP-12. 2 to 10 Latin letters, never the project's Jira key. Empty: made from the project's key (b-importer → BI, backend → BACK). Tasks from Jira keep their Jira keys.",
    },
  },
  {
    key: "delivery.new-task-target",
    meta: {
      label: "New tasks go to",
      type: "text",
      
      placeholder: "CRUISE",
      help: "Where Slack's /cruise and Chat's Create task put a new task: CRUISE — made in Cruise, no Jira issue — or JIRA_AND_CRUISE — a Jira issue first, then the task made from it. Empty: CRUISE. JIRA_AND_CRUISE needs the project's Jira project.",
    },
  },
  // Notifications
  {
    key: "delivery.notifications",
    meta: {
      label: "Notifications",
      type: "json",
      help: "What Cruise tells people as a task goes: the channels it writes to, its messages — the built-in ones as the project changed them, and the project's own — whom each mentions in each channel, and the task's Slack channel. Empty: every connected channel gets the built-in messages, and no task channel opens.",
    },
  },
  {
    key: "delivery.slack-task-notices",
    meta: {
      label: "Tell authors in Slack",
      type: "toggle",
      help: "A task with no tracker tells its author in Slack when a message about it — its pull request opened, its QA agent's verdict, done, closed by hand — reached nobody through the channels above. Slack must be connected.",
    },
  },
  // GitHub Issues
  {
    key: "delivery.github-intake-enabled",
    meta: {
      label: "Take tasks from GitHub issues",
      type: "toggle",
      
      help: "Open issues in the project's repositories — only those with the label below when one is set — become tasks with the project's key; they are polled with the Jira sync. Off until switched on.",
    },
  },
  {
    key: "delivery.github-intake-webhooks",
    meta: {
      label: "Instant updates from GitHub",
      type: "toggle",
      
      help: "On: an issue opened, labelled, edited, reopened or closed in the project's repositories reaches the project within seconds, through the Cruise GitHub App's webhook; the regular sync stays as the safety net. Needs Take tasks from GitHub issues, and the platform's webhook set up (see below). Off until switched on.",
    },
  },
  {
    key: "delivery.github-intake-label",
    meta: {
      label: "Issue label",
      type: "text",
      
      placeholder: "every open issue",
      help: "Only open issues with this label are taken, for example cruise. Empty: every open issue in the project's repositories.",
    },
  },
  {
    key: "delivery.github-intake-type-labels",
    meta: {
      label: "Labels to task types",
      type: "json",
      
      help: "A JSON object, label to task type: {\"bug\": \"Bug\"}. The first of an issue's labels named here picks its type (and so its phases); none named, it is a Task.",
    },
  },
  { key: "delivery.branch-slug-max", meta: { label: "Max branch slug length", type: "number" } },
  // PR & Review
  { key: "delivery.approval-threshold", meta: { label: "Approval threshold", type: "number" } },
  { key: "delivery.auto-rerequest-reviewers-enabled", meta: { label: "Re-request reviewers after fixes", type: "toggle" } },
  { key: "delivery.pr-fix-ci", meta: { label: "Auto-fix failing CI on PRs", type: "toggle", help: "When CI on a watched PR turns red — a task PR after Implement / in Review, or a QA fix PR — run a Claude session on that branch to fix the build. Failure details (failed jobs and tests) are read from CircleCI and given to the session when available. A red/pending PR is never auto-merged regardless of this." } },
  { key: "delivery.pr-fix-ci-max-attempts", meta: { label: "CI-fix sessions per PR", type: "number", min: 1, help: "How many CI-fix sessions one pull request may get in a row. Past this many the portal starts no more on that build and says so in the task's or the bug fix's log; a green build or Request Changes — on a bug fix, Retry too — gives it the full number again. Default 3." } },
  { key: "delivery.review-comment-noise-rules", meta: { label: "Bot comment noise rules", type: "json", help: "PR review comments matching any rule are dropped before a Claude session is spawned: no session, no phase hold, no reviewer re-request. JSON array of strings; each rule is \"login\" (silence that author entirely), \"login: phrase\", or \"login: phrase1 + phrase2\" — every phrase must appear, case-insensitive; login \"*\" applies the phrases to any author. With no rules nothing is dropped. Example: [\"review-bot: All checks passed\", \"*: Quality Gate passed\"]." } },
  { key: "delivery.repo-reviewers", meta: { label: "Reviewers per repository", type: "json", help: "Who to request review from when a task enters Review, per repository — e.g. {\"backend\": [\"alice\", \"bob\"], \"web\": [\"carol\"]}. A repository not listed here gets nobody asked, and the card says so." } },
  { key: "delivery.frontend-paths", meta: { label: "Frontend folders", type: "text", placeholder: "frontend, ui", help: "Where the frontend lives inside a repository — folder names (matched at any depth, e.g. \"frontend\" catches accounting/frontend/src/App.tsx) or path prefixes like \"apps/web\". A pull request that only touches these asks the frontend reviewers below and nobody else; one that touches them among other files asks both lists; one that touches none of them asks the repository's reviewers. Leave empty and nothing changes: every pull request asks the repository's reviewers, and its files are never read." } },
  { key: "delivery.reviewers-frontend", meta: { label: "Frontend PR reviewers", type: "text", help: "Who reviews frontend changes. Asked alone when a task's pull request only touches the folders above, and alongside the repository's reviewers when it touches both halves. Also the frontend list in the QA bug-fix prompt, and what the QA-comment rework falls back to when a pull request has no reviewers of its own yet." } },
  { key: "delivery.reviewers-bots", meta: { label: "Bot PR reviewers", type: "text", help: "Accounts whose judgement is an opinion rather than a decision. Four things follow from being on this list: their approval is not a human approval (a task does not leave Review, and a QA fix PR is not auto-merged, until at least one approval comes from somebody outside the list); their requested changes do not hold a task in Review, while a person's do; their comments reach the agent labelled BOT, which must find the described case in this PR's code before changing a line and otherwise answers \"Not reproducible\"; and they are never asked for a re-review after their comments are answered, which used to loop — a re-review produces fresh comments, which produce another session. These bots are ordinary GitHub user accounts, so the portal cannot recognise them by itself. They are also the accounts asked to review early, as soon as a pull request opens: see Bot reviewers per pull request. Leave it empty and nothing is gated: every approval counts as human and every comment as a person's, exactly as before." } },
  { key: "delivery.pr-max-files-backend", meta: { label: "Max files per backend PR", type: "number" } },
  { key: "delivery.pr-max-lines-backend", meta: { label: "Max lines per backend PR", type: "number" } },
  { key: "delivery.pr-max-files-frontend", meta: { label: "Max files per frontend PR", type: "number" } },
  { key: "delivery.pr-title-format", meta: { label: "PR title format", type: "text" } },
  { key: "delivery.tdd-required", meta: { label: "Require TDD", type: "toggle", help: "Implement writes the tests first, then the code. Has no effect while Run tests in agent sessions is off — no test is written then." } },
  { key: "delivery.run-tests-in-sessions", meta: { label: "Run tests in agent sessions", type: "toggle", help: "On (default): Implement writes tests from the acceptance criteria and runs them, an acceptance-bug fix starts from a failing test, and review and QA rounds re-run the tests. Off: none of them writes or runs a test — they check the build and the linter only, and CircleCI runs the tests on the pull request. A red build then goes to the CI-fix session (Auto-fix failing CI on PRs), which still runs the tests CI reported; with that switch off too, a red build waits for a person. An acceptance bug always follows the same setting as its task, and external agents follow it as well. A test a reviewer asks for by name is still written, just not run." } },
  { key: "delivery.max-handoff-doc-chars", meta: { label: "Max handoff doc size (chars)", type: "number" } },
  // QA
  { key: "delivery.qa-handover-enabled", meta: { label: "QA hand-over", type: "toggle", help: "Approving Review hands the task over to QA: a read-only session — or the external agent that implemented it — reads the ticket and the final pull requests, the portal writes the fields below to the Jira issue, and only then does the task move on (the issue to the status map's Ready / approved status). A task with no QA phase after Review hands over to the release: only Migration config is worked out, Notes for QA says \"QA was skipped.\", and the task closes. The fields go to the task's Jira issue, or the one linked to it; a task with neither is not handed over. Retry and Fill in by hand on the card when it fails. Off: approving Review moves the task on at once and nothing is written — for a Jira that has no such custom fields." } },
  { key: "delivery.qa-handover-notes-field", meta: { label: "QA hand-over: Notes for QA field", type: "text", placeholder: "customfield_10000", help: "The Jira custom field the hand-over writes Notes for QA into — two sections, \"What to test on top of the ticket:\" and \"What else could be affected:\", each \"Nothing to add.\" when there is nothing; just \"QA was skipped.\" on a task with no QA phase. A custom field id (customfield_N, see the Jira fields inspector), or off to leave it out." } },
  { key: "delivery.qa-handover-migration-field", meta: { label: "QA hand-over: Migration config field", type: "text", placeholder: "customfield_10001", help: "The Jira custom field the hand-over writes Migration config into — the database, settings and deploy steps the release needs, or \"None\". A custom field id (customfield_N), or off to leave it out." } },
  { key: "delivery.qa-handover-agent-wait-minutes", meta: { label: "QA hand-over: wait for the agent (min)", type: "number", min: 1, help: "For a task an external agent implemented, that agent is asked for the hand-over first; this is how long it has to take the work order. Not taken by then — or failed, or gone quiet — a local session does it. Default 15." } },
  { key: "delivery.qa-dev-testing-label", meta: { label: "Dev-testing Jira label", type: "text", help: "Jira label for issues a developer tests themselves. Two effects: a new task for a labelled issue gets no QA phases at all — its Review is the last one, and approving it closes the task and moves the issue to the done status; and on a task that does have QA phases, the label lets a non-QA user press Start QA. The QA role (and managers) can always start QA. Leave empty to turn both off." } },
  { key: "delivery.qa-bugfix-enabled", meta: { label: "QA bug-fix automation", type: "toggle", help: "When a QA task hits the Rework status or has bug sub-tasks, auto-open a fix PR per bug." } },
  { key: "delivery.qa-bugfix-auto-merge", meta: { label: "Auto-merge fix PRs at approval threshold", type: "toggle", help: "Squash-merge a fix PR into the task branch once it reaches the approval threshold (only when CI is green)." } },
  { key: "delivery.qa-bugfix-max-review-attempts", meta: { label: "Max review attempts per fix PR", type: "number", help: "How many failed review sessions a fix PR tolerates before its unaddressed comments stop blocking everything else on that PR. Each failure is written to the bug log; on exhaustion the bug gets a Jira comment. The merge gate is NOT affected — red or pending CI and CHANGES_REQUESTED still block a merge. Default 3." } },
  { key: "delivery.qa-bugfix-auto-rework", meta: { label: "Auto-rework merged fixes", type: "toggle", help: "When QA moves a bug back to the Rework status after its fix merged, automatically start a new fix attempt (new -rN branch and PR)." } },
  { key: "delivery.bug-status-map", meta: { label: "Bug status map (fix progress)", type: "json", help: "Jira status set on the bug at each fix milestone: fixStart (session starts), fixPrOpen (fix PR opened), fixMerged (fix PR merged). The rework key is the status that re-queues a merged fix; reviewActivity is set on the fix PR's first approval." } },
  // AI Engines
  { key: "delivery.models-by-phase", meta: { label: "Model per phase", type: "json", help: "The AI engine and model each phase runs on; a phase left out follows Default." } },
  { key: "delivery.engine-auth", meta: { label: "Engine auth", type: "json", help: "How each AI engine signs in: by subscription or by API key." } },
  { key: "delivery.codex-binary", meta: { label: "Codex binary", type: "text" } },
  { key: "delivery.gemini-binary", meta: { label: "Gemini binary", type: "text" } },
  // Watchdog
  { key: "delivery.phase-watchdog-enabled", meta: { label: "Idle-watchdog auto-restart", type: "toggle", help: "Auto-restart a phase whose Claude session produces no output for the idle timeout." } },
  { key: "delivery.phase-idle-timeout-ms", meta: { label: "Idle timeout (min)", type: "number", help: "Minutes with no output before a phase is treated as hung and restarted." } },
  { key: "delivery.phase-watchdog-interval-ms", meta: { label: "Watchdog check interval (min)", type: "number", help: "How often the watchdog checks for hung phases, in minutes." } },
  { key: "delivery.phase-watchdog-max-restarts", meta: { label: "Max restarts before giving up", type: "number", help: "Mark the phase FAILED after this many restarts without progress." } },
  { key: "delivery.session-max-minutes", meta: { label: "Session time limit (min)", type: "number", placeholder: "240", min: 0, help: "The longest one agent session may run, however much it prints: a phase's, a review round's, a bug fix's, a QA hand-over's. It counts from each start of the session — a watchdog restart or a restart of the portal starts it over. One that reaches it is stopped with the processes still in its tree (a running build's Gradle client, npm), its project's Gradle daemons too once no other session of the project runs, and ends as failed, with the reason in the task's Log; nothing restarts it by itself — Retry & continue does. The idle watchdog stops sessions that print nothing; this one stops those that never stop. Applies to sessions started after a change. Default 240; 0 = no limit." } },
  { key: "delivery.reconcile-max-resumes", meta: { label: "Max startup auto-resumes", type: "number", help: "After a server restart, auto-resume a still-running phase at most this many times before marking it FAILED. Stops an out-of-memory/restart loop from resuming the same phase forever." } },
];

// ---- Source connectors (the old Sources tab) ------------------------------

export interface SourceConnectorMeta {
  /** The setting that holds the connector's configuration. */
  key: string;
  /** The integration health check that proves the connection; null for a setting that is not a connection. */
  health: string | null;
  title: string;
  description: string;
}

export const SOURCE_CONNECTORS: SourceConnectorMeta[] = [
  {
    key: "sources.jira",
    health: "jira",
    title: "Jira",
    description:
      "The custom field behind each role (QA, Score, Flagged, Affected Products and Projects, Test server, Team Effort, Migration config), how many of an issue's newest comments each reader takes, which image attachments are downloaded, and how often a failed call is repeated. The address and the account are the Jira connection's, above.",
  },
  {
    key: "sources.git",
    health: "github",
    title: "GitHub",
    description:
      "The REST and GraphQL addresses, the URL the portal clones a repository from and the one an external agent's work order names — both with {org} and {repo} — and how often a failed call is repeated. The token is the GitHub connection's, above.",
  },
  {
    key: "sources.figma",
    health: "figma",
    title: "Figma",
    description:
      "The API address, the pace every read keeps to the account's rate budget — a request per pace.intervalMs with one token; a 429 waited out pace.retries times, for at most pace.maxRetryWaitMs each; and how long a read may wait for its turn in its token's queue (pace.maxQueueWaitMs, from one interval to an hour, no limit when left out) — how many frames a render call asks for and a task reads, how deep and long a frame's outline goes, and how long a read design is cached. The token is the Figma connection's, above.",
  },
  {
    key: "sources.collector",
    health: null,
    title: "Collector",
    description:
      "Off until enabled is true — then Refresh on a task's Sources tab collects it, and with collectOnPhaseStart every phase start of a task without a snapshot does too. Its threads, how many days a finished task keeps its snapshots, how many attachments, linked issues and Figma screens it takes, how many more sources an agent's run may ask for (requests.perExecution) and how many fresh snapshots (requests.refreshesPerRun, 2 when left out), and the link rules: a regular expression found in a link, whose first group is the id.",
  },
  {
    key: "sources.phases",
    health: null,
    title: "Phases",
    description:
      "Which tasks' phases read their snapshot together with the Jira excerpt — read: off (the excerpt alone, as before), per-task (the tasks switched on in their Sources tab) or all — and waitSeconds: how long a phase start with no finished snapshot waits for the one it asks for, then reads the excerpt alone (0 waits for none, 600 at most). A phase that reads the snapshot is pointed at its folder — the analysis, Implement, Review, the QA agent's queue, and the agents' work orders — and so are a task's review rounds, QA reworks, bug fixes and QA hand-over, when there is one.",
  },
  {
    key: "sources.confluence",
    health: "confluence",
    title: "Confluence",
    description:
      "Off until enabled is true, and while the section is blank. The site whose links are pages, where the API calls go (the site, or Atlassian's gateway for a token with scopes), how many pages a snapshot loads from the ticket, the images kept with a page, how long a page's file may run, how often a failed call is repeated, and exclude: links to spaces — none of whose pages a snapshot takes — and to pages or folders, or their ids, which keep out everything under them. The account is the Confluence connection's, above.",
  },
  {
    key: "sources.data-api",
    health: "data-api",
    title: "Data API",
    description:
      "Off until enabled is true, and while the section is blank. An HTTP + JSON API over the organization's own data: name — what the prompts call the product, Acme for \"Acme data\" — the API address, the GET a connection test makes and the OpenAPI document it checks the recipes against, the calls allowed (* one path segment, ** any), which links are sources of which recipe, the recipes — the calls that make up each kind of source, an answer kept under its as for the steps after it — how much of an answer a file shows, and the retry policy. The token is the Data API connection's, above.",
  },
  {
    key: "sources.cloudwatch",
    health: "cloudwatch",
    title: "CloudWatch Logs",
    description:
      "Off until enabled is true, and while the section is blank. The region and the log sources one may ask for — a log group, what an id looks like, the query with {id} and {limit}, the data API's call the window is read from (window.api), and optionally preload: {\"with\": \"job\", \"max\": 3} to take the lines of the jobs a ticket links to with every snapshot — how much one query may take, and the masks every line passes before it is kept. The keys are the CloudWatch Logs connection's, above.",
  },
];

// ---- The custom editors' lines (the old Delivery AI Flow tab) -------------

/** The line the old Delivery AI Flow tab showed above or under a key's custom editor, in place of its help. */
export const EDITOR_LEADS: Record<string, ReactNode> = {
  "delivery.jira-status-map": (
    <>
      Which Jira status to set at each delivery milestone — applied only while <strong>Auto Jira transitions</strong> above is on.
      Each is yours to choose: nothing is assumed for a milestone left unset.
    </>
  ),
  "delivery.bug-status-map": "Which Jira status to set on a QA bug as its AI fix progresses. Nothing is assumed for a milestone left unset.",
  "delivery.phases-by-issue-type": "Which delivery phases run for each Jira issue type. Unlisted types use Default.",
  "delivery.jira-project-key": "The Jira project the bot pulls tasks from.",
  "delivery.jira-ready-status": "Issues in this status are picked up for delivery. With no status chosen, nothing is taken from Jira.",
  "delivery.models-by-phase":
    "The AI engine and model each phase runs on; a phase left out follows Default. With nothing set, every phase runs Claude on its default model.",
  "delivery.engine-auth":
    "How each AI engine signs in: Claude with the organization's Claude subscription; OpenAI and Gemini with their API keys (Organization settings → Connections → AI Engine API) unless set to a subscription here.",
  "delivery.repo-reviewers": (
    <>
      Who to request review from when a task enters Review. A repository not listed here gets nobody asked, and the
      card says so. The accounts of Bot PR reviewers named for a repository are the only bots its pull requests get as
      early reviewers; a repository that names none gets any of them.
    </>
  ),
};

// ---- One key's words ---------------------------------------------------------

/** How a settings page names and explains one key. */
export interface KeyText {
  label: string;
  /** Shown under the name; a page falls back to the row's own description when there is none. */
  help?: ReactNode;
  placeholder?: string;
  /** A number's smallest value: the form saves nothing less. */
  min?: number;
  /** An email address: the browser checks its shape. */
  email?: boolean;
  /** A multi-select's choices, saved as a JSON array of their values. */
  options?: MultiselectOption[];
  /** A text value's only choices: the editor is a list to pick from, and the row shows the choice's label. */
  choices?: TextChoice[];
}

/** One value a text setting may take, and how the page names it. */
export interface TextChoice {
  value: string;
  label: string;
}

/**
 * [key]'s name and help, from wherever the old page kept them: the Delivery AI Flow fields, the connection fields, the
 * source connectors. A key none of them knows — one added later, or a row of an unknown key — is shown by its name,
 * so a page can always render it.
 */
export function keyText(key: string): KeyText {
  const delivery = DELIVERY_FIELDS.find((field) => field.key === key)?.meta;
  if (delivery) {
    return { label: delivery.label, help: EDITOR_LEADS[key] ?? delivery.help, placeholder: delivery.placeholder, min: delivery.min };
  }
  const field = FIELD_META[key];
  if (field) {
    return {
      label: field.label,
      help: field.helpText ?? field.description,
      placeholder: field.placeholder,
      email: field.type === "email",
      options: field.options,
    };
  }
  const more = MORE_FIELDS[key];
  if (more) return more;
  const connector = SOURCE_CONNECTORS.find((source) => source.key === key);
  if (connector) return { label: connector.health ? `${connector.title} connector` : connector.title, help: connector.description };
  return { label: key };
}

// ---- Keys the old page had no field for ---------------------------

/** The settings the code read but no page showed: each has a row of its own now. */
const MORE_FIELDS: Record<string, KeyText> = {
  "delivery.claude-models": {
    label: "Claude models",
    help:
      "The model names Model per phase offers once Claude is picked, in this order. Suggestions only: the field there " +
      "takes any other name, and an empty one runs the CLI's own default. Claude's CLI takes its aliases — opus, sonnet — " +
      "as well as full model names. Change the list when Anthropic releases or retires a model; it applies at once.",
  },
  "delivery.codex-models": {
    label: "Codex models",
    help:
      "The model names Model per phase offers once Codex is picked, in this order. Suggestions only: the field there " +
      "takes any other name, and an empty one runs the CLI's own default. Change the list when OpenAI releases or retires " +
      "a model; it applies at once.",
  },
  "delivery.gemini-models": {
    label: "Gemini models",
    help:
      "The model names Model per phase offers once Gemini is picked, in this order. Suggestions only: the field there " +
      "takes any other name, and an empty one runs the CLI's own default. Gemini's CLI takes its aliases — auto, pro, " +
      "flash, flash-lite — as well as full model names. Change the list when Google releases or retires a model; it " +
      "applies at once.",
  },
  "platform.signup-mode": {
    label: "Sign-up mode",
    help:
      "Who may make a new account. Closed: nobody but people of the company domains, by Google, and anyone with an " +
      "open invitation. Invite only: anyone the server's allowed email domains admit makes an account and waits for an " +
      "invitation. Open: they make an organization of their own. Applies from the next request.",
    choices: [
      { value: "CLOSED", label: "Closed" },
      { value: "INVITE_ONLY", label: "Invite only" },
      { value: "OPEN", label: "Open" },
    ],
  },
  "platform.cli-install": {
    label: "CLI install instructions",
    help:
      "Markdown. The Install block of the Delivery page's guide (How to use → The command line) shows it to everyone who " +
      "signs in: where to get the package and the commands that install it. Empty, the guide shows generic steps.",
  },
  "platform.terms-url": {
    label: "Terms page",
    help: "An https:// address. The sign-up page links it under Create account; empty, it shows no link.",
    placeholder: "https://example.com/terms",
  },
  "platform.privacy-url": {
    label: "Privacy Policy page",
    help: "An https:// address. The sign-up page links it under Create account; empty, it shows no link.",
    placeholder: "https://example.com/privacy",
  },
  "platform.max-projects-per-organization": {
    label: "Projects per organization",
    help:
      "How many projects an organization may have, archived ones included — archiving frees no place. One more is " +
      "refused with a sentence asking the Cruise team for more. Empty: 5.",
    min: 1,
  },
  "platform.organizations-per-person": {
    label: "Organizations per person",
    help: "How many organizations one person may create that are not archived: a whole number from 1 to 100. Default 3.",
    min: 1,
  },
  "platform.new-organization-settings": {
    label: "New organization settings",
    help:
      "The settings every new organization starts with — an object of keys and their values: an organization's setting, " +
      "or a project's, which each of its projects follows until it sets its own. Checked on save: no secrets, no server " +
      "or QA settings, nothing that names who an organization is or what its projects work on (its GitHub organization, " +
      "a Jira project, repositories, reviewers); Jira, Git and Figma sources must be present. Changes apply to " +
      "organizations made afterwards.",
  },
  "platform.restricted-integrations": {
    label: "Restricted integrations",
    help:
      "Integrations an organization may use only once it is allowed them — Platform admin → Organizations → its page → " +
      "Integrations, where one can be allowed before it is restricted. Anywhere else its card on Organization settings → " +
      "Connections, its rows in project settings and its source connector are hidden and not used; what was saved stays. " +
      "Ticking one warns of the organizations that would lose it. Jira, GitHub, Files and the Claude subscription are never " +
      "restricted. Changes apply at once.",
  },
  "platform.github-app.webhook-secret": {
    label: "GitHub App webhook secret",
    help:
      "The secret of the Cruise GitHub App's webhook — GitHub → the app's settings → Webhook, with Webhook URL " +
      "https://<this portal>/api/github/webhook, content type application/json, the Issues permission (read) and the " +
      "Issues event. Every delivery is checked against it; unset, the portal takes none. Each organization then connects " +
      "its installation of the app in Organization settings → GitHub, and projects switch on Instant updates from GitHub " +
      "in their GitHub Issues settings.",
  },
  "platform.github-app.install-url": {
    label: "GitHub App install link",
    help:
      "Where the Cruise GitHub App is installed on a GitHub account: its public page's installations/new address. " +
      "Organization settings → GitHub offers it to a manager before they connect the app; unset, the page only says to " +
      "install the app.",
  },
  "platform.email.enabled": {
    label: "Email sending",
    help:
      "Off: nothing is sent — sign-up, verification and password reset answer as usual, keep their links, and say email " +
      "isn't set up. Send test email works either way.",
  },
  // The host, user name and password have no help here: each row's own description says what the email
  // provider wants there — the provider's facts are settings, not code — and a row shows it when the page has no help.
  "platform.email.smtp-host": {
    label: "SMTP host",
    placeholder: "smtp.example.com",
  },
  "platform.email.smtp-port": {
    label: "SMTP port",
    help: "587 with STARTTLS, 465 with TLS.",
    min: 1,
  },
  "platform.email.smtp-tls": {
    label: "SMTP security",
    help: "STARTTLS is required, never skipped: a server that does not offer it is refused. TLS: encrypted from the first byte.",
    choices: [
      { value: "STARTTLS", label: "STARTTLS" },
      { value: "TLS", label: "TLS" },
    ],
  },
  "platform.email.smtp-username": {
    label: "SMTP user name",
  },
  "platform.email.smtp-password": {
    label: "SMTP password",
  },
  "platform.email.from-address": {
    label: "From address",
    help: "The address every message is from — an identity the provider has verified for the sending domain.",
    placeholder: "hello@example.com",
  },
  "platform.email.from-name": {
    label: "From name",
    help: "The name every message is from.",
    placeholder: "Cruise",
  },
  "platform.email.reply-to": {
    label: "Reply-to address",
    help: "Where replies go. Empty: to the From address.",
  },
  "platform.company-domains": {
    label: "Company domains",
    help:
      "Email domains, a JSON array such as [\"acme.example\"]: addresses that belong to a company's Google Workspace. The " +
      "sign-up form makes them no account, and no link the portal mails sets their password (one set earlier still " +
      "works). While sign-up is Closed, a Google sign-in from a Workspace whose primary domain is listed still makes an " +
      "account. Nobody joins an organization by domain: people join by invitation, or make their own. Matched whole and " +
      "in any case. An empty list: no company domains.",
  },
  "platform.google-consumer-domains": {
    label: "Google consumer domains",
    help:
      "Email domains of Google's own consumer accounts, a JSON array — [\"gmail.com\", \"googlemail.com\"], as Google " +
      "documents them. Google signs someone in only where it is authoritative: a verified address of one of these domains, " +
      "or a Google Workspace account. Anyone else is refused at Continue with Google and signs in with email and password. " +
      "An empty list: Workspace accounts only.",
  },
  "platform.github-token-hosts": {
    label: "GitHub hosts for a person's own token",
    help:
      "Host names, a JSON array such as [\"github.com\", \"api.github.com\"]: where a person's own GitHub token may be sent. " +
      "A task runs under its owner's token only while every GitHub address of its project (Sources → git: API, GraphQL and clone " +
      "addresses) is one of these; otherwise under the organization's own token, and the task's log says why. Add a GitHub " +
      "Enterprise host here to let people's tokens reach it. An empty list: no person's token is sent anywhere.",
  },
  "platform.invitations.max-open-per-org": {
    label: "Open invitations per organization",
    help: "Open invitations an organization may have at once. 0 stops invitations. Empty: 100.",
    min: 0,
  },
  "platform.invitations.sends-per-hour-per-org": {
    label: "Invitations per organization per hour",
    help: "Invitation emails an organization may send in an hour. 0 stops invitations. Empty: 50.",
    min: 0,
  },
  "platform.invitations.sends-per-day-per-address": {
    label: "Invitations per address per day",
    help: "Invitation emails one address may receive in a day. 0 stops invitations. Empty: 5.",
    min: 0,
  },
  "platform.invitations.sends-per-hour-overall": {
    label: "Invitations per hour, all organizations",
    help: "Invitation emails all organizations together may send in an hour. 0 stops invitations. Empty: 500.",
    min: 0,
  },
  "delivery.github-approve-phases": {
    label: "Approve on GitHub at these phases",
    help:
      "When a developer or lead approves one of these phases here, Cruise also approves the task's pull requests on GitHub " +
      "under their own GitHub token for the project (My profile) — never the portal's or the task owner's. The autopilots' " +
      "moves and a QA agent's approvals post nothing. GitHub refuses an approval of your own pull request. None selected: " +
      "nothing is approved on GitHub.",
    options: [
      { value: "IMPLEMENT", label: "Implement", hint: "Approving Implement, as the task moves to Review." },
      { value: "REVIEW", label: "Review", hint: "Approving Review, as the task moves to QA or closes." },
      { value: "PREPARATION", label: "Preparation", hint: "Approving the QA environment's preparation." },
      { value: "TESTING", label: "Testing", hint: "Approving Testing." },
      { value: "TEST_RESULT", label: "Test result", hint: "Approving the test result, as the task closes." },
    ],
  },
  "delivery.pr-merge-enabled": {
    label: "Merge pull requests from Cruise",
    help:
      "On: the project's Lead gets Merge on each of a task's pull requests, and Merge all, from the moment its review is " +
      "approved until the task is Done — under their own GitHub token for the project (My profile). A pull request is ready " +
      "with the approvals the project asks for, one of them a person's, and no conflicts and no failing build at the last " +
      "check; GitHub has the final word. Nothing moves the task. Default off.",
  },
  "delivery.pr-merge-method": {
    label: "Merge method",
    help: "How a merge from Cruise merges a pull request; the repository must allow that method on GitHub. Default: squash.",
    choices: [
      { value: "SQUASH", label: "Squash and merge" },
      { value: "MERGE", label: "Create a merge commit" },
      { value: "REBASE", label: "Rebase and merge" },
    ],
  },
  "delivery.pr-merge-delete-branch": {
    label: "Delete the branch after merging",
    help:
      "Deletes a pull request's branch on GitHub once Cruise has merged it. QA deploys from the task's branches, so deleting " +
      "a branch before QA is over can break the test environment. Default off.",
  },
  "delivery.close-by-role": {
    label: "Who may close a task as done",
    help:
      "Who gets Close as done… in a task's ⋯, at which phase: a role ticked under a phase may close a task that is in it. " +
      "The task goes to Done at once, whatever runs on it stopped first, with the reason given; its Jira issue and open pull " +
      "requests as the person chooses. The organization's manager always may. Nothing ticked: nobody else may. Fill with " +
      "defaults ticks Developer before QA, QA in the QA phases, Lead and Project Manager in every phase, Product Owner before Review.",
  },
  "delivery.early-reviewers-phase": {
    label: "Early reviewers asked",
    help:
      "When a task's pull request gets its early reviewers — the bots below and the people who lead the task — before " +
      "the reviewers per repository are asked on entering Review. After Implement: as soon as Implement opens the pull " +
      "request, while the phase waits for its approval; their comments are answered there as on any open pull request. " +
      "On entering Review: together with the reviewers per repository. Each pull request is asked once; a new one is " +
      "asked again. Default: after Implement.",
    choices: [
      { value: "IMPLEMENT", label: "After Implement" },
      { value: "REVIEW", label: "On entering Review" },
    ],
  },
  "delivery.review-rounds-max": {
    label: "Review rounds per pull request",
    help:
      "How many review rounds a pull request may have before Cruise stops the task for a person — a round being a " +
      "reviewer's questions, then the answer of Cruise or of the account that opened the pull request. At the limit no " +
      "new round starts: the task shows Needs a person and Cruise says so on the pull request; Continue with Cruise gives " +
      "the pull request as many rounds again. Default 10.",
    min: 1,
  },
  "delivery.review-bots-wait-minutes": {
    label: "Wait for review bots (minutes)",
    help:
      "How long Cruise waits, from the start of Review, for the review bots it asked on the pull requests to review them and " +
      "for its own answers to them, before the Jira issue moves to the status named for Review bots finished anyway; the " +
      "task's log names who did not review. 0: no wait. Default 120.",
    min: 0,
  },
  "delivery.pr-growth-max-percent": {
    label: "Pull request growth allowed (%)",
    help:
      "By how much a pull request may change more files than when Implement was approved before Cruise stops the task " +
      "for a person — the task then shows Needs a person, with the new files. Files that match Files not counted in PR " +
      "growth are left out. Continue with Cruise makes the files of that moment the new baseline. Default 50: growth of " +
      "more than half stops the task.",
    min: 0,
  },
  "delivery.pr-growth-uncounted-paths": {
    label: "Files not counted in PR growth",
    help:
      "Files that grow with a change rather than with its scope — lock files, generated code, migrations — left out when " +
      "Cruise weighs a pull request's growth. A JSON array of patterns, case-insensitive: a file's name, with * for any " +
      "characters in it, in every folder (\"*.lock\", \"go.sum\"); a folder ending in /, with everything in it at any " +
      "depth (\"migrations/\", \"db/changelog/\"); a leading / ties a pattern to the repository's root (\"/vendor/\"). " +
      "Leave it empty and every file counts.",
    placeholder: '["*.lock", "package-lock.json", "migrations/"]',
  },
  "delivery.bot-reviewers-count": {
    label: "Bot reviewers per pull request",
    help:
      "How many accounts of Bot PR reviewers are asked early on each pull request, picked at random — from the ones a " +
      "repository's entry in Reviewers per repository names, when it names any, else from all of them. A bot GitHub " +
      "refuses (not a collaborator of the repository) is noted in the task's log and another is asked in its place. " +
      "0 asks no bot. Default 2.",
    min: 0,
  },
  "delivery.assignee-reviewer-enabled": {
    label: "Ask the task's people early",
    help:
      "The task's owner and its Jira assignee are asked early too, when Cruise knows their GitHub account — from their " +
      "personal GitHub token or their GitHub sign-in. Whoever opened the pull request is never asked: GitHub does not " +
      "allow it. Default on.",
  },
  "delivery.session-sandbox": {
    label: "Session sandbox",
    help:
      "On: every agent CLI the portal starts — a phase's or side session, a chat reply or summary, AGENTS.md " +
      "generation, a document Summary — runs in a bubblewrap sandbox of its own: its project's directory alone, the " +
      "system read-only, a /tmp and a /proc of its own, nothing of the portal's files; it stops with everything it " +
      "started. Fail-closed: while the self-check below says the sandbox cannot run on this server, every agent run " +
      "is refused with that reason and none starts unsandboxed — switch it on only once the check says Available and " +
      "the server's check script passes. Applies to runs started after a change. Default off.",
    choices: [
      { value: "off", label: "Off" },
      { value: "on", label: "On" },
    ],
  },
  "delivery.claude-credit-exhausted-patterns": {
    label: "Claude usage-limit patterns",
    help:
      "Regular expressions, a JSON array, matched against what the Claude CLI says about a run itself — never the agent's " +
      "text or its tools' output. A match means the subscription's usage limit was reached: every project on it pauses " +
      "until the limit resets — the time Claude's message gives, or Resume a paused Claude credential after — or a " +
      "manager resumes it on Organization settings → Connections → AI Engine API. A rate limit or an overload passes by itself: leave it out. A " +
      "failed run that looks like a limit and matches none is written to the server log, with its line, to add here. For a " +
      "run that signs in with an API key, a match means the key's credit ran out.",
  },
  "delivery.claude-invalid-key-patterns": {
    label: "Claude API key refused patterns",
    help:
      "Regular expressions, a JSON array, matched against what the Claude CLI says about a run that signs in with an API " +
      "key — never the agent's text or its tools' output. A match means the API refused the key: every project on it pauses " +
      "until a manager replaces the key or resumes it on Organization settings → Connections → AI Engine API.",
  },
  "delivery.claude-invalid-token-patterns": {
    label: "Claude subscription token refused patterns",
    help:
      "Regular expressions, a JSON array, matched against the Claude CLI's own error reports about a run that signs in " +
      "with a subscription token — never a retry it is still making, a plain line, the agent's text or its tools' output. " +
      "A match means the API refused the token (a bad paste, a token cut short, revoked or expired): every project on it " +
      "pauses until a manager replaces the token or resumes it on Organization settings → Connections → AI Engine API. Empty: a refused token " +
      "pauses nothing, and each run fails on its own.",
  },
  "delivery.claude-rate-limit-patterns": {
    label: "Claude API key rate-limit patterns",
    help:
      "Regular expressions, a JSON array, matched against what the Claude CLI says about a run that signs in with an API " +
      "key once it stopped retrying — never a retry it is still making. A match means the key's rate limit or an overload " +
      "held: its projects pause for the minutes below.",
  },
  "delivery.claude-pause-retry-minutes": {
    label: "Resume a paused Claude credential after (min)",
    help:
      "Used when Claude's message gives no reset time — for a subscription's usage limit, and for an API key's credit or " +
      "rate limit; twice as long each time it comes back soon after, up to a day. A refused API key or subscription token " +
      "waits for a manager. 0 = only a manager resumes it.",
    min: 0,
  },
  "delivery.gemini-quota-patterns": {
    label: "Gemini quota patterns",
    help:
      "Regular expressions, a JSON array, matched against what the Gemini CLI says while a run goes on. A match means " +
      "Google refused a call for a quota of the key's plan. Nothing is paused — the CLI retries by itself: the session's " +
      "log and the chat say what the lines mean and what to do. Saved empty, the CLI's words stand alone.",
  },
  "delivery.chat-max-turns": {
    label: "Chat max turns",
    help: "The most turns — tool calls and replies — the agent may take to answer one chat message. Default 30.",
    min: 1,
  },
  "delivery.repo-refresh-enabled": {
    label: "Scheduled repository refresh",
    help: "Fetch the cloned Target repos on a schedule (Repository refresh interval, under Platform admin → Platform settings), so task branches start from an up-to-date base; with worktree isolation the main clone is fast-forwarded too. Off: only Refresh in the Repositories panel fetches them. Default on.",
  },
  "delivery.rework-triage-enabled": {
    label: "Triage moves to Rework",
    help: "When someone moves a Review or QA issue to Rework in Jira, look for why — a Jira comment around the move, or review comments on the open pull requests — and take the task back to Implement with that text as the change request; finding none, say so on the card. A task with acceptance-bug sub-tasks is left to the bug-fix flow. Default on.",
  },
  "delivery.rework-evidence-window-minutes": {
    label: "Rework evidence window (min)",
    help: "How far before and after a move to Rework the triage looks for the comment that explains it, in minutes. Default 120.",
    min: 1,
  },
  "delivery.bot-github-login": {
    label: "Bot GitHub login",
    help: "The portal's own GitHub account — the author of a pull request when the task's owner has no personal token. It is never asked to review (GitHub refuses the whole request when the author is among the reviewers), and the reviewer pickers mark it. Leave empty when there is none.",
    placeholder: "cruise-bot",
  },
  "delivery.qa-test-server-url": {
    label: "Test server address",
    help:
      "Where an issue's test server answers, from its Jira Test server label (Stage-12): {name} is the label's name in " +
      "lower case, {number} its number — https://qa-{number}.{name}.example.com/ makes Stage-12 " +
      "https://qa-12.stage.example.com/. The card links the label there, and a QA agent tests against it. Empty: no " +
      "address — the card shows the label alone, and a QA agent is given the QA app's address above.",
    placeholder: "https://qa-{number}.{name}.example.com/",
  },
  "delivery.chat-turn-timeout-minutes": {
    label: "Chat reply timeout (min)",
    help: "Minutes the agent may take to answer one chat message before it is stopped. Default 8.",
    min: 1,
  },
  "delivery.chat-turns-per-organization": {
    label: "Chat replies per organization",
    help:
      "How many chat messages one organization may have the agent answering at once on this server, across all its " +
      "projects and chats. Each answer runs a Claude CLI of its own, outside the session slots. A message past it is " +
      "refused before anything starts; the person who sent it is told to send it again when an answer finishes, and the " +
      "text stays in the message box. Only an organization with a concurrent-session limit of its own is capped " +
      "(Platform admin → Organizations → the organization → Concurrent sessions): one with the server's limit only is " +
      "not. Default 2.",
    min: 1,
  },
  "delivery.repo-refresh-interval-ms": {
    label: "Repository refresh interval (min)",
    help: "How often every project's cloned repositories are fetched, in minutes — for the projects whose Scheduled repository refresh is on. Default 30.",
  },
};

// ---- Built-in defaults -------------------------------------------------------------

/**
 * What applies of a key while no level sets it, as a row would store it: the default its readers in the server fall back
 * to — every switch, and the numbers and words whose help names theirs. A Set opens at it. A key not listed has no
 * default the page knows: a field starts empty, a switch off.
 */
const DEFAULTS: Record<string, string> = {
  // Switches
  "delivery.auto-start-enabled": "false",
  "delivery.new-tasks-run-with-skills": "true",
  "delivery.npm-provision-enabled": "true",
  "delivery.jira-sync-enabled": "true",
  "delivery.auto-jira-transitions-enabled": "true",
  "delivery.assign-recommended-reviewer": "false",
  "delivery.repo-refresh-enabled": "true",
  "delivery.auto-rerequest-reviewers-enabled": "true",
  "delivery.pr-fix-ci": "true",
  "delivery.pr-merge-enabled": "false",
  "delivery.pr-merge-delete-branch": "false",
  "delivery.tdd-required": "true",
  "delivery.run-tests-in-sessions": "true",
  "delivery.slack-task-notices": "true",
  "delivery.qa-handover-enabled": "false",
  "delivery.qa-bugfix-enabled": "false",
  "delivery.qa-bugfix-auto-merge": "true",
  "delivery.qa-bugfix-auto-rework": "true",
  "delivery.rework-triage-enabled": "true",
  "delivery.phase-watchdog-enabled": "true",
  "delivery.session-sandbox": "off",
  "delivery.assignee-reviewer-enabled": "true",
  // Numbers and words
  "delivery.early-reviewers-phase": "IMPLEMENT",
  "delivery.pr-merge-method": "SQUASH",
  "delivery.github-approve-phases": "[]",
  "delivery.doc-storage-targets": '["LOCAL"]',
  "delivery.bot-reviewers-count": "2",
  "delivery.review-rounds-max": "10",
  "delivery.review-bots-wait-minutes": "120",
  "delivery.pr-growth-max-percent": "50",
  "delivery.external-lease-minutes": "120",
  "delivery.external-lease-expiry-limit": "3",
  "delivery.qa-agent-resolution-mode": "advisory",
  "delivery.qa-clarification-max-rounds": "3",
  "delivery.qa-agent-silence-minutes": "30",
  "delivery.chat-max-turns": "30",
  "delivery.pr-fix-ci-max-attempts": "3",
  "delivery.qa-handover-agent-wait-minutes": "15",
  "delivery.qa-bugfix-max-review-attempts": "3",
  "delivery.rework-evidence-window-minutes": "120",
  "delivery.git-timeout-minutes": "15",
  "delivery.http-connect-timeout-seconds": "10",
  "delivery.http-read-timeout-seconds": "120",
  "delivery.phase-start-max-prepare-minutes": "30",
  "delivery.node-modules-warmup-wait-seconds": "120",
  "delivery.chat-turn-timeout-minutes": "8",
  "delivery.chat-turns-per-organization": "2",
  "delivery.session-max-minutes": "240",
  "delivery.repo-refresh-interval-ms": "1800000",
};

/** [key]'s built-in default as a row would store it; undefined when the page does not know it. */
export function builtInDefault(key: string): string | undefined {
  return DEFAULTS[key];
}

// ---- The parts of a settings page ------------------------------------------------

/** A section's title on its page; a section the UI does not know is shown under its id. */
const SECTION_TITLES: Record<string, string> = {
  "PROJECT:ai-engines": "AI engines",
  "PROJECT:execution": "Phase execution",
  "PROJECT:jira": "Jira",
  "PROJECT:repositories": "Repositories & branches",
  "PROJECT:pr-review": "PR & Review",
  "PROJECT:qa": "QA",
  "PROJECT:sources": "Sources",
  "PROJECT:tasks": "Tasks",
  "PROJECT:notifications": "Notifications",
  "PROJECT:github-issues": "GitHub Issues",
  "PLATFORM:execution-paths": "Execution & paths",
  "PLATFORM:agent-builds": "Agent builds",
  "PLATFORM:scheduling": "Scheduling",
  "PLATFORM:watchdog": "Watchdog",
  "PLATFORM:agent-sessions": "Agent sessions",
  "PLATFORM:sources": "Sources",
  "PLATFORM:sign-up": "Sign-up",
  "PLATFORM:integrations": "Integrations",
  "PLATFORM:email": "Email",
  "PLATFORM:invitations": "Invitations",
};

/**
 * The connection card of an organization's section: its title, icon and description. The section's id is the name of
 * its connection test — but for the AI engines' API keys and the Claude subscription, which have none.
 */
export function connectionOf(section: string): IntegrationMeta | undefined {
  if (section === "ai-engine-keys") return AI_ENGINES_INTEGRATION;
  if (section === "claude") return CLAUDE_SUBSCRIPTION_INTEGRATION;
  return INTEGRATIONS.find((integration) => integration.id === section);
}

/** Whether an organization's section has a connection test. */
export function hasConnectionTest(section: string): boolean {
  return section !== "ai-engine-keys" && section !== "claude" && INTEGRATIONS.some((integration) => integration.id === section);
}

/** The title of section [section] of the keys that live on [level]. */
export function sectionTitle(level: string, section: string): string {
  if (level === "ORG") return connectionOf(section)?.title ?? section;
  return SECTION_TITLES[`${level}:${section}`] ?? section;
}
