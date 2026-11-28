--
-- The portal's schema: 51 tables, their constraints and indexes, as pg_dump writes them (--schema-only --no-owner
-- --no-privileges), with the session settings taken out. A later change to the schema is a change set of its own.
--

CREATE TABLE public.audit_logs (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    username character varying(100) NOT NULL,
    action character varying(100) NOT NULL,
    module character varying(50),
    target_entity character varying(50),
    target_id character varying(100),
    outcome character varying(10) NOT NULL,
    details character varying(2000),
    "timestamp" timestamp with time zone DEFAULT now() NOT NULL,
    org_id uuid,
    project_id uuid
);


--
-- Name: chat_messages; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.chat_messages (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    chat_id uuid NOT NULL,
    role character varying(20) NOT NULL,
    phase character varying(20),
    content text NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    author character varying(200),
    project_id uuid NOT NULL
);


--
-- Name: chats; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.chats (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    task_id uuid,
    title text NOT NULL,
    repo_targets text NOT NULL,
    primary_repo character varying(100) NOT NULL,
    cli_session_id uuid,
    turn_status character varying(20) DEFAULT 'IDLE'::character varying NOT NULL,
    status character varying(20) DEFAULT 'ACTIVE'::character varying NOT NULL,
    created_by character varying(200),
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    edit_mode boolean DEFAULT false NOT NULL,
    project_id uuid NOT NULL,
    engine character varying(30),
    model character varying(100)
);


--
-- Name: claude_credit_pauses; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.claude_credit_pauses (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    org_id uuid NOT NULL,
    project_id uuid,
    token_fingerprint character varying(64) NOT NULL,
    paused_at timestamp with time zone DEFAULT now() NOT NULL,
    resume_at timestamp with time zone,
    reason character varying(500),
    detected_task_id uuid,
    resumed_at timestamp with time zone,
    resumed_by uuid,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    kind character varying(16) DEFAULT 'USAGE_LIMIT'::character varying NOT NULL,
    CONSTRAINT ck_claude_credit_pauses_kind CHECK (((kind)::text = ANY ((ARRAY['USAGE_LIMIT'::character varying, 'CREDIT'::character varying, 'INVALID_KEY'::character varying, 'RATE_LIMIT'::character varying, 'INVALID_TOKEN'::character varying])::text[])))
);


--
-- Name: delivery_agents; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.delivery_agents (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    name character varying(100) NOT NULL,
    owner_email character varying(200) NOT NULL,
    phases character varying(200) NOT NULL,
    token_hash character varying(64),
    status character varying(20) DEFAULT 'ACTIVE'::character varying NOT NULL,
    last_seen_at timestamp with time zone,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    project_id uuid NOT NULL
);


--
-- Name: delivery_bug_fix_feedback; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.delivery_bug_fix_feedback (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    bug_fix_id uuid NOT NULL,
    source character varying(20) NOT NULL,
    author character varying(200),
    comment text NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    project_id uuid NOT NULL
);


--
-- Name: delivery_bug_fix_prs; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.delivery_bug_fix_prs (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    bug_fix_id uuid NOT NULL,
    repo character varying(100) NOT NULL,
    fix_branch character varying(200) NOT NULL,
    base_branch character varying(200) NOT NULL,
    pr_url character varying(500),
    approval_count integer DEFAULT 0 NOT NULL,
    review_monitor_active boolean DEFAULT false NOT NULL,
    review_comments_handled integer DEFAULT 0 NOT NULL,
    merged boolean DEFAULT false NOT NULL,
    last_review_check timestamp with time zone,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    review_attempts integer DEFAULT 0 NOT NULL,
    approved_by text,
    review_owed_comment_ids text,
    closed boolean DEFAULT false NOT NULL,
    ci_fix_attempts integer DEFAULT 0 NOT NULL,
    merged_at timestamp with time zone,
    project_id uuid NOT NULL
);


--
-- Name: delivery_bug_fixes; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.delivery_bug_fixes (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    task_id uuid NOT NULL,
    bug_key character varying(20) NOT NULL,
    bug_summary character varying(500),
    status character varying(20) NOT NULL,
    session_key uuid NOT NULL,
    log_output text,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    started_at timestamp with time zone,
    merged_at timestamp with time zone,
    watchdog_restarts integer DEFAULT 0 NOT NULL,
    fix_report text,
    rework_count integer DEFAULT 0 NOT NULL,
    project_id uuid NOT NULL
);


--
-- Name: delivery_feedback; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.delivery_feedback (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    task_id uuid NOT NULL,
    phase character varying(20) NOT NULL,
    author character varying(200),
    comment text NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    repos character varying(1000),
    project_id uuid NOT NULL
);


--
-- Name: delivery_insights; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.delivery_insights (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    task_id uuid NOT NULL,
    phase character varying(20) NOT NULL,
    source character varying(100) NOT NULL,
    summary text NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    project_id uuid NOT NULL
);


--
-- Name: delivery_phase_timings; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.delivery_phase_timings (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    task_id uuid NOT NULL,
    phase character varying(20) NOT NULL,
    started_at timestamp with time zone,
    completed_at timestamp with time zone,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    project_id uuid NOT NULL
);


--
-- Name: delivery_qa_clarifications; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.delivery_qa_clarifications (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    task_id uuid NOT NULL,
    phase character varying(20) NOT NULL,
    round_no integer NOT NULL,
    question text NOT NULL,
    asked_at timestamp with time zone NOT NULL,
    question_comment_id character varying(32),
    question_posted_at timestamp with time zone,
    answered_at timestamp with time zone,
    answered_by character varying(200),
    answer_comments text,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    project_id uuid NOT NULL
);


--
-- Name: delivery_repo_targets; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.delivery_repo_targets (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    task_id uuid NOT NULL,
    repo character varying(100) NOT NULL,
    branch character varying(200) NOT NULL,
    branch_created boolean DEFAULT false NOT NULL,
    pr_url character varying(500),
    review_monitor_active boolean DEFAULT false NOT NULL,
    approval_count integer DEFAULT 0 NOT NULL,
    last_review_check timestamp with time zone,
    review_comments_handled integer DEFAULT 0 NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    review_doc_generated boolean DEFAULT false NOT NULL,
    review_doc_attempts integer DEFAULT 0 NOT NULL,
    reviewers_requested character varying(500),
    approved_by text,
    review_doc_from_agent boolean DEFAULT false NOT NULL,
    attempt_discarded boolean DEFAULT false NOT NULL,
    pr_state character varying(16),
    pr_conflicts boolean,
    pr_unresolved_threads integer,
    pr_ci_state character varying(16),
    review_owed_comment_ids text,
    recommended_reviewers text,
    ci_fix_attempts integer DEFAULT 0 NOT NULL,
    project_id uuid NOT NULL,
    early_reviewers_requested character varying(500)
);


--
-- Name: delivery_repos; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.delivery_repos (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    name character varying(100) NOT NULL,
    cloned_at timestamp with time zone,
    last_fetched_at timestamp with time zone,
    last_fetch_status character varying(20),
    last_fetch_error text,
    last_refreshed_by character varying(200),
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    project_id uuid NOT NULL
);


--
-- Name: delivery_task_log_archive; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.delivery_task_log_archive (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    task_id uuid NOT NULL,
    phase character varying(20) NOT NULL,
    epoch integer NOT NULL,
    reason character varying(30) NOT NULL,
    log_text text NOT NULL,
    log_length integer NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    project_id uuid NOT NULL
);


--
-- Name: delivery_tasks; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.delivery_tasks (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    issue_key character varying(20) NOT NULL,
    summary character varying(500),
    phase character varying(20) NOT NULL,
    phase_status character varying(20) NOT NULL,
    log_output text,
    started_by character varying(100),
    started_at timestamp with time zone,
    completed_at timestamp with time zone,
    jira_status character varying(50),
    current_repo_index integer DEFAULT 0 NOT NULL,
    queued boolean DEFAULT false NOT NULL,
    queued_at timestamp with time zone,
    expert_phases character varying(100) DEFAULT ''::character varying NOT NULL,
    source character varying(20) DEFAULT 'JIRA'::character varying NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    issue_type character varying(50),
    phases character varying(100) DEFAULT ''::character varying NOT NULL,
    test_server character varying(100),
    autopilot boolean DEFAULT false NOT NULL,
    last_activity_at timestamp with time zone,
    watchdog_restarts integer DEFAULT 0 NOT NULL,
    reconcile_resumes integer DEFAULT 0 NOT NULL,
    qa_comment_watermark timestamp without time zone,
    qa_auto_deploy_status character varying(20),
    qa_auto_deploy_note text,
    jira_transition_error text,
    assignee character varying(200),
    assignee_email character varying(200),
    operator_email character varying(200),
    rework_repos character varying(1000),
    github_token_error text,
    github_token_error_at timestamp without time zone,
    jira_labels text,
    phase_executors character varying(1000),
    qa_agent_resolution character varying(20),
    qa_agent_resolution_at timestamp with time zone,
    rework_handled_at timestamp with time zone,
    rework_warning text,
    qa_agent_name character varying(100),
    qa_agent_taken_at timestamp with time zone,
    qa_agent_resolution_phase character varying(20),
    qa_handed_over_at timestamp with time zone,
    qa_tester text,
    start_requested_at timestamp with time zone,
    start_request text,
    log_epoch integer DEFAULT 0 NOT NULL,
    queue_start_failures integer DEFAULT 0 NOT NULL,
    project_id uuid NOT NULL,
    tracker character varying(20) DEFAULT 'JIRA'::character varying NOT NULL,
    description text,
    CONSTRAINT ck_delivery_tasks_tracker CHECK (((tracker)::text = ANY (ARRAY[('JIRA'::character varying)::text, ('NONE'::character varying)::text, ('GITHUB'::character varying)::text])))
);


--
-- Name: github_app_installations; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.github_app_installations (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    installation_id bigint NOT NULL,
    org_id uuid NOT NULL,
    account_login character varying(100) NOT NULL,
    account_type character varying(20),
    connected_by character varying(255),
    connected_at timestamp with time zone DEFAULT now() NOT NULL
);


--
-- Name: github_webhook_deliveries; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.github_webhook_deliveries (
    id uuid NOT NULL,
    delivery_id character varying(100) NOT NULL,
    event character varying(50) NOT NULL,
    action character varying(50),
    installation_id bigint,
    repository character varying(200),
    projects integer DEFAULT 0 NOT NULL,
    received_at timestamp with time zone NOT NULL
);


--
-- Name: jira_handovers; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.jira_handovers (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    task_id uuid NOT NULL,
    phase character varying(20) NOT NULL,
    trigger_kind character varying(30) NOT NULL,
    requested_by character varying(255) NOT NULL,
    worked_by character varying(255),
    state character varying(20) NOT NULL,
    qa_notes text,
    migration_config text,
    error text,
    started_at timestamp with time zone NOT NULL,
    finished_at timestamp with time zone,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    project_id uuid NOT NULL
);


--
-- Name: org_integrations; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.org_integrations (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    org_id uuid NOT NULL,
    integration character varying(40) NOT NULL,
    enabled_by uuid,
    enabled_at timestamp with time zone DEFAULT now() NOT NULL
);


--
-- Name: org_invitation_project_roles; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.org_invitation_project_roles (
    invitation_project_id uuid NOT NULL,
    role_id uuid NOT NULL
);


--
-- Name: org_invitation_projects; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.org_invitation_projects (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    invitation_id uuid NOT NULL,
    project_id uuid NOT NULL
);


--
-- Name: org_invitations; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.org_invitations (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    org_id uuid NOT NULL,
    email character varying(255) NOT NULL,
    role_id uuid,
    status character varying(16) DEFAULT 'PENDING'::character varying NOT NULL,
    token_hash character(64) NOT NULL,
    invited_by uuid,
    expires_at timestamp with time zone NOT NULL,
    sent_at timestamp with time zone,
    send_count integer DEFAULT 0 NOT NULL,
    accepted_by uuid,
    status_changed_at timestamp with time zone,
    status_changed_by uuid,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT org_invitations_status_check CHECK (((status)::text = ANY (ARRAY[('PENDING'::character varying)::text, ('ACCEPTED'::character varying)::text, ('DECLINED'::character varying)::text, ('REVOKED'::character varying)::text, ('EXPIRED'::character varying)::text])))
);


--
-- Name: org_members; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.org_members (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    org_id uuid NOT NULL,
    user_id uuid NOT NULL,
    role_id uuid,
    invited_by uuid,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    last_project_id uuid
);


--
-- Name: organizations; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.organizations (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    slug character varying(63) NOT NULL,
    name character varying(200) NOT NULL,
    website character varying(255),
    status character varying(20) DEFAULT 'PENDING'::character varying NOT NULL,
    session_limit integer,
    local_sessions boolean DEFAULT false NOT NULL,
    created_by uuid,
    status_reason character varying(500),
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    qa_enabled boolean DEFAULT false NOT NULL,
    status_changed_at timestamp with time zone,
    status_changed_by uuid,
    outbound_exempt boolean DEFAULT false NOT NULL,
    engine_subscriptions boolean DEFAULT false NOT NULL,
    closes_with_last_member boolean DEFAULT true NOT NULL,
    checklist_suggested boolean DEFAULT true NOT NULL,
    CONSTRAINT ck_organizations_session_limit CHECK (((session_limit IS NULL) OR (session_limit >= 1))),
    CONSTRAINT ck_organizations_status CHECK (((status)::text = ANY (ARRAY[('PENDING'::character varying)::text, ('ACTIVE'::character varying)::text, ('SUSPENDED'::character varying)::text, ('ARCHIVED'::character varying)::text])))
);


--
-- Name: phase_executions; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.phase_executions (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    task_id uuid,
    bug_fix_id uuid,
    kind character varying(20) NOT NULL,
    issue_key character varying(60) NOT NULL,
    repo character varying(100),
    branch character varying(200),
    phase_key character varying(40) NOT NULL,
    attempt integer DEFAULT 1 NOT NULL,
    worker_id character varying(100) DEFAULT 'local'::character varying NOT NULL,
    state character varying(20) NOT NULL,
    engine_id character varying(30),
    model character varying(100),
    auth_method character varying(20),
    error character varying(1000),
    started_at timestamp with time zone,
    finished_at timestamp with time zone,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    claim_token character varying(64),
    lease_expires_at timestamp with time zone,
    payload_guidance text,
    claimed_by character varying(100),
    required_agent character varying(100),
    mode character varying(20) DEFAULT 'INITIAL'::character varying NOT NULL,
    payload_feedback text,
    return_status character varying(20),
    project_id uuid NOT NULL,
    settings_version integer,
    run_facts jsonb
);


--
-- Name: project_member_roles; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.project_member_roles (
    project_member_id uuid NOT NULL,
    role_id uuid NOT NULL
);


--
-- Name: project_members; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.project_members (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    project_id uuid NOT NULL,
    member_id uuid NOT NULL,
    added_by uuid,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL
);


--
-- Name: projects; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.projects (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    org_id uuid NOT NULL,
    key character varying(40) NOT NULL,
    name character varying(200) NOT NULL,
    storage_key character varying(63) NOT NULL,
    archived_at timestamp with time zone,
    created_by uuid,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    archived_by uuid,
    qa_enabled boolean DEFAULT true NOT NULL,
    CONSTRAINT ck_projects_key CHECK (((key)::text ~ '^[a-z0-9]([a-z0-9-]{0,38}[a-z0-9])?$'::text)),
    CONSTRAINT ck_projects_storage_key CHECK (((storage_key)::text ~ '^([a-z0-9][a-z0-9-]{0,62})?$'::text))
);


--
-- Name: prompt_templates; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.prompt_templates (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    org_id uuid NOT NULL,
    project_id uuid,
    prompt_key character varying(40) NOT NULL,
    version integer NOT NULL,
    body text,
    created_by uuid,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT prompt_templates_version_check CHECK ((version > 0))
);


--
-- Name: refresh_tokens; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.refresh_tokens (
    id uuid NOT NULL,
    user_id uuid NOT NULL,
    session_id uuid NOT NULL,
    expires_at timestamp with time zone NOT NULL,
    used_at timestamp with time zone,
    revoked_at timestamp with time zone,
    created_at timestamp with time zone DEFAULT now() NOT NULL
);


--
-- Name: research_conflicts; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.research_conflicts (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    task_id uuid NOT NULL,
    conflicts text NOT NULL,
    found_by character varying(100) NOT NULL,
    asked character varying(255),
    jira_comment_id character varying(32),
    jira_posted_at timestamp with time zone,
    jira_error text,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    project_id uuid NOT NULL
);


--
-- Name: roles; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.roles (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    name character varying(50) NOT NULL,
    description character varying(255),
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    scope character varying(10) DEFAULT 'PROJECT'::character varying NOT NULL,
    CONSTRAINT ck_roles_scope CHECK (((scope)::text = ANY (ARRAY[('PLATFORM'::character varying)::text, ('ORG'::character varying)::text, ('PROJECT'::character varying)::text])))
);


--
-- Name: session_prompts; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.session_prompts (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    execution_id uuid NOT NULL,
    project_id uuid NOT NULL,
    prompt text NOT NULL,
    templates jsonb DEFAULT '{}'::jsonb NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL
);


--
-- Name: settings; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.settings (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    key character varying(100) NOT NULL,
    value text NOT NULL,
    category character varying(30) NOT NULL,
    encrypted boolean DEFAULT false NOT NULL,
    description character varying(500),
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    org_id uuid,
    project_id uuid,
    CONSTRAINT ck_settings_level CHECK (((project_id IS NULL) OR (org_id IS NOT NULL)))
);


--
-- Name: slack_questions; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.slack_questions (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    task_id uuid NOT NULL,
    project_id uuid NOT NULL,
    kind character varying(30) NOT NULL,
    ref_id uuid NOT NULL,
    channel_id character varying(32) NOT NULL,
    message_ts character varying(32) NOT NULL,
    asked_at timestamp with time zone NOT NULL,
    answered_at timestamp with time zone,
    answered_by character varying(255),
    answer_text text,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT ck_slack_questions_kind CHECK (((kind)::text = ANY ((ARRAY['RESEARCH'::character varying, 'QA_CLARIFICATION'::character varying])::text[])))
);


--
-- Name: source_items; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.source_items (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    snapshot_id uuid NOT NULL,
    source_id character varying(500) NOT NULL,
    kind character varying(30) NOT NULL,
    title text,
    ref text,
    path character varying(1000),
    revision character varying(100),
    status character varying(20) NOT NULL,
    reason text NOT NULL,
    problem text,
    loaded_by character varying(100) NOT NULL,
    execution_id uuid,
    size_bytes bigint,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    project_id uuid NOT NULL
);


--
-- Name: source_snapshots; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.source_snapshots (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    task_id uuid NOT NULL,
    number integer NOT NULL,
    status character varying(20) NOT NULL,
    trigger_kind character varying(20) NOT NULL,
    requested_by character varying(255) NOT NULL,
    error text,
    jira_updated_at timestamp with time zone,
    stale_since timestamp with time zone,
    queued_at timestamp with time zone NOT NULL,
    started_at timestamp with time zone,
    finished_at timestamp with time zone,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    project_id uuid NOT NULL
);


--
-- Name: task_bugs; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.task_bugs (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    project_id uuid NOT NULL,
    task_id uuid NOT NULL,
    bug_key character varying(20) NOT NULL,
    summary character varying(500) NOT NULL,
    description text,
    status character varying(50) DEFAULT 'Open'::character varying NOT NULL,
    source character varying(20) NOT NULL,
    reported_by character varying(200),
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT task_bugs_source_check CHECK (((source)::text = ANY (ARRAY[('QA_AGENT'::character varying)::text, ('PERSON'::character varying)::text])))
);


--
-- Name: task_key_sequences; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.task_key_sequences (
    project_id uuid NOT NULL,
    last_number integer NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL
);


--
-- Name: task_link_rejections; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.task_link_rejections (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    project_id uuid NOT NULL,
    task_id uuid NOT NULL,
    provider character varying(20) NOT NULL,
    external_id character varying(200) NOT NULL,
    rejected_by character varying(200),
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT task_link_rejections_provider_check CHECK (((provider)::text = ANY (ARRAY[('JIRA'::character varying)::text, ('GITHUB'::character varying)::text])))
);


--
-- Name: task_links; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.task_links (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    project_id uuid NOT NULL,
    task_id uuid NOT NULL,
    provider character varying(20) NOT NULL,
    external_id character varying(200) NOT NULL,
    url character varying(500),
    is_primary boolean DEFAULT false NOT NULL,
    state character varying(20) DEFAULT 'OPEN'::character varying NOT NULL,
    state_checked_at timestamp with time zone,
    linked_by character varying(200),
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT task_links_provider_check CHECK (((provider)::text = ANY (ARRAY[('JIRA'::character varying)::text, ('GITHUB'::character varying)::text]))),
    CONSTRAINT task_links_state_check CHECK (((state)::text = ANY (ARRAY[('OPEN'::character varying)::text, ('CLOSED'::character varying)::text, ('GONE'::character varying)::text])))
);


--
-- Name: task_prompts; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.task_prompts (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    task_id uuid NOT NULL,
    project_id uuid NOT NULL,
    prompt_key character varying(40) NOT NULL,
    version integer NOT NULL,
    body text NOT NULL,
    created_by uuid,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT task_prompts_version_check CHECK ((version > 0))
);


--
-- Name: task_settings; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.task_settings (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    task_id uuid NOT NULL,
    project_id uuid NOT NULL,
    version integer NOT NULL,
    reason character varying(20) NOT NULL,
    setting_values jsonb NOT NULL,
    prompts jsonb NOT NULL,
    changed_keys jsonb DEFAULT '[]'::jsonb NOT NULL,
    created_by character varying(255),
    created_at timestamp with time zone DEFAULT now() NOT NULL
);


--
-- Name: task_slack_channels; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.task_slack_channels (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    task_id uuid NOT NULL,
    project_id uuid NOT NULL,
    channel_id character varying(32) NOT NULL,
    channel_name character varying(80) NOT NULL,
    archived_at timestamp with time zone,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL
);


--
-- Name: task_snapshot_reading; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.task_snapshot_reading (
    task_id uuid NOT NULL,
    chosen_by character varying(255) NOT NULL,
    chosen_at timestamp with time zone DEFAULT now() NOT NULL,
    project_id uuid NOT NULL
);


--
-- Name: user_email_tokens; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.user_email_tokens (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    user_id uuid NOT NULL,
    purpose character varying(20) NOT NULL,
    token_hash character(64) NOT NULL,
    email character varying(255) NOT NULL,
    expires_at timestamp with time zone NOT NULL,
    used_at timestamp with time zone,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT user_email_tokens_purpose_check CHECK (((purpose)::text = ANY (ARRAY[('VERIFY_EMAIL'::character varying)::text, ('RESET_PASSWORD'::character varying)::text])))
);


--
-- Name: user_identities; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.user_identities (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    user_id uuid NOT NULL,
    provider character varying(20) NOT NULL,
    subject character varying(255) NOT NULL,
    name character varying(255),
    linked_at timestamp with time zone DEFAULT now() NOT NULL,
    last_used_at timestamp with time zone,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT user_identities_provider_check CHECK (((provider)::text = ANY (ARRAY[('GOOGLE'::character varying)::text, ('GITHUB'::character varying)::text, ('ATLASSIAN'::character varying)::text])))
);


--
-- Name: user_project_tokens; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.user_project_tokens (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    user_id uuid NOT NULL,
    project_id uuid NOT NULL,
    github_token character varying(1000) NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL
);


--
-- Name: user_roles; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.user_roles (
    user_id uuid NOT NULL,
    role_id uuid NOT NULL
);


--
-- Name: users; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.users (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    email character varying(255) NOT NULL,
    password character varying(255),
    first_name character varying(100),
    last_name character varying(100),
    enabled boolean DEFAULT true NOT NULL,
    auth_provider character varying(20) DEFAULT 'LOCAL'::character varying NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    last_project_id uuid,
    email_verified_at timestamp with time zone,
    credentials_changed_at timestamp with time zone,
    credentials_version integer DEFAULT ((floor((random() * (1073741823)::double precision)) + (1)::double precision))::integer NOT NULL,
    last_seen_at timestamp with time zone,
    disabled_by_platform boolean DEFAULT false NOT NULL
);


--
-- Name: audit_logs audit_logs_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.audit_logs
    ADD CONSTRAINT audit_logs_pkey PRIMARY KEY (id);


--
-- Name: chat_messages chat_messages_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.chat_messages
    ADD CONSTRAINT chat_messages_pkey PRIMARY KEY (id);


--
-- Name: chats chats_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.chats
    ADD CONSTRAINT chats_pkey PRIMARY KEY (id);


--
-- Name: claude_credit_pauses claude_credit_pauses_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.claude_credit_pauses
    ADD CONSTRAINT claude_credit_pauses_pkey PRIMARY KEY (id);


--
-- Name: delivery_agents delivery_agents_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.delivery_agents
    ADD CONSTRAINT delivery_agents_pkey PRIMARY KEY (id);


--
-- Name: delivery_agents delivery_agents_token_hash_key; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.delivery_agents
    ADD CONSTRAINT delivery_agents_token_hash_key UNIQUE (token_hash);


--
-- Name: delivery_bug_fix_feedback delivery_bug_fix_feedback_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.delivery_bug_fix_feedback
    ADD CONSTRAINT delivery_bug_fix_feedback_pkey PRIMARY KEY (id);


--
-- Name: delivery_bug_fix_prs delivery_bug_fix_prs_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.delivery_bug_fix_prs
    ADD CONSTRAINT delivery_bug_fix_prs_pkey PRIMARY KEY (id);


--
-- Name: delivery_bug_fixes delivery_bug_fixes_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.delivery_bug_fixes
    ADD CONSTRAINT delivery_bug_fixes_pkey PRIMARY KEY (id);


--
-- Name: delivery_feedback delivery_feedback_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.delivery_feedback
    ADD CONSTRAINT delivery_feedback_pkey PRIMARY KEY (id);


--
-- Name: delivery_insights delivery_insights_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.delivery_insights
    ADD CONSTRAINT delivery_insights_pkey PRIMARY KEY (id);


--
-- Name: delivery_phase_timings delivery_phase_timings_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.delivery_phase_timings
    ADD CONSTRAINT delivery_phase_timings_pkey PRIMARY KEY (id);


--
-- Name: delivery_qa_clarifications delivery_qa_clarifications_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.delivery_qa_clarifications
    ADD CONSTRAINT delivery_qa_clarifications_pkey PRIMARY KEY (id);


--
-- Name: delivery_repo_targets delivery_repo_targets_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.delivery_repo_targets
    ADD CONSTRAINT delivery_repo_targets_pkey PRIMARY KEY (id);


--
-- Name: delivery_repos delivery_repos_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.delivery_repos
    ADD CONSTRAINT delivery_repos_pkey PRIMARY KEY (id);


--
-- Name: delivery_task_log_archive delivery_task_log_archive_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.delivery_task_log_archive
    ADD CONSTRAINT delivery_task_log_archive_pkey PRIMARY KEY (id);


--
-- Name: delivery_tasks delivery_tasks_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.delivery_tasks
    ADD CONSTRAINT delivery_tasks_pkey PRIMARY KEY (id);


--
-- Name: github_app_installations github_app_installations_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.github_app_installations
    ADD CONSTRAINT github_app_installations_pkey PRIMARY KEY (id);


--
-- Name: github_webhook_deliveries github_webhook_deliveries_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.github_webhook_deliveries
    ADD CONSTRAINT github_webhook_deliveries_pkey PRIMARY KEY (id);


--
-- Name: jira_handovers jira_handovers_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.jira_handovers
    ADD CONSTRAINT jira_handovers_pkey PRIMARY KEY (id);


--
-- Name: org_integrations org_integrations_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.org_integrations
    ADD CONSTRAINT org_integrations_pkey PRIMARY KEY (id);


--
-- Name: org_invitation_project_roles org_invitation_project_roles_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.org_invitation_project_roles
    ADD CONSTRAINT org_invitation_project_roles_pkey PRIMARY KEY (invitation_project_id, role_id);


--
-- Name: org_invitation_projects org_invitation_projects_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.org_invitation_projects
    ADD CONSTRAINT org_invitation_projects_pkey PRIMARY KEY (id);


--
-- Name: org_invitations org_invitations_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.org_invitations
    ADD CONSTRAINT org_invitations_pkey PRIMARY KEY (id);


--
-- Name: org_members org_members_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.org_members
    ADD CONSTRAINT org_members_pkey PRIMARY KEY (id);


--
-- Name: organizations organizations_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.organizations
    ADD CONSTRAINT organizations_pkey PRIMARY KEY (id);


--
-- Name: phase_executions phase_executions_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.phase_executions
    ADD CONSTRAINT phase_executions_pkey PRIMARY KEY (id);


--
-- Name: project_member_roles pk_project_member_roles; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.project_member_roles
    ADD CONSTRAINT pk_project_member_roles PRIMARY KEY (project_member_id, role_id);


--
-- Name: user_roles pk_user_roles; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.user_roles
    ADD CONSTRAINT pk_user_roles PRIMARY KEY (user_id, role_id);


--
-- Name: project_members project_members_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.project_members
    ADD CONSTRAINT project_members_pkey PRIMARY KEY (id);


--
-- Name: projects projects_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.projects
    ADD CONSTRAINT projects_pkey PRIMARY KEY (id);


--
-- Name: prompt_templates prompt_templates_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.prompt_templates
    ADD CONSTRAINT prompt_templates_pkey PRIMARY KEY (id);


--
-- Name: refresh_tokens refresh_tokens_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.refresh_tokens
    ADD CONSTRAINT refresh_tokens_pkey PRIMARY KEY (id);


--
-- Name: research_conflicts research_conflicts_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.research_conflicts
    ADD CONSTRAINT research_conflicts_pkey PRIMARY KEY (id);


--
-- Name: roles roles_name_key; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.roles
    ADD CONSTRAINT roles_name_key UNIQUE (name);


--
-- Name: roles roles_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.roles
    ADD CONSTRAINT roles_pkey PRIMARY KEY (id);


--
-- Name: session_prompts session_prompts_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.session_prompts
    ADD CONSTRAINT session_prompts_pkey PRIMARY KEY (id);


--
-- Name: settings settings_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.settings
    ADD CONSTRAINT settings_pkey PRIMARY KEY (id);


--
-- Name: slack_questions slack_questions_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.slack_questions
    ADD CONSTRAINT slack_questions_pkey PRIMARY KEY (id);


--
-- Name: source_items source_items_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.source_items
    ADD CONSTRAINT source_items_pkey PRIMARY KEY (id);


--
-- Name: source_snapshots source_snapshots_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.source_snapshots
    ADD CONSTRAINT source_snapshots_pkey PRIMARY KEY (id);


--
-- Name: task_bugs task_bugs_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.task_bugs
    ADD CONSTRAINT task_bugs_pkey PRIMARY KEY (id);


--
-- Name: task_key_sequences task_key_sequences_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.task_key_sequences
    ADD CONSTRAINT task_key_sequences_pkey PRIMARY KEY (project_id);


--
-- Name: task_link_rejections task_link_rejections_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.task_link_rejections
    ADD CONSTRAINT task_link_rejections_pkey PRIMARY KEY (id);


--
-- Name: task_links task_links_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.task_links
    ADD CONSTRAINT task_links_pkey PRIMARY KEY (id);


--
-- Name: task_prompts task_prompts_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.task_prompts
    ADD CONSTRAINT task_prompts_pkey PRIMARY KEY (id);


--
-- Name: task_settings task_settings_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.task_settings
    ADD CONSTRAINT task_settings_pkey PRIMARY KEY (id);


--
-- Name: task_slack_channels task_slack_channels_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.task_slack_channels
    ADD CONSTRAINT task_slack_channels_pkey PRIMARY KEY (id);


--
-- Name: task_snapshot_reading task_snapshot_reading_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.task_snapshot_reading
    ADD CONSTRAINT task_snapshot_reading_pkey PRIMARY KEY (task_id);


--
-- Name: chats uq_chats_id_project; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.chats
    ADD CONSTRAINT uq_chats_id_project UNIQUE (id, project_id);


--
-- Name: chats uq_chats_task; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.chats
    ADD CONSTRAINT uq_chats_task UNIQUE (task_id);


--
-- Name: delivery_agents uq_delivery_agents_project_name; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.delivery_agents
    ADD CONSTRAINT uq_delivery_agents_project_name UNIQUE (project_id, name);


--
-- Name: delivery_bug_fixes uq_delivery_bug_fixes_id_project; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.delivery_bug_fixes
    ADD CONSTRAINT uq_delivery_bug_fixes_id_project UNIQUE (id, project_id);


--
-- Name: delivery_bug_fixes uq_delivery_bug_fixes_task_bug; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.delivery_bug_fixes
    ADD CONSTRAINT uq_delivery_bug_fixes_task_bug UNIQUE (task_id, bug_key);


--
-- Name: delivery_phase_timings uq_delivery_phase_timings_task_phase; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.delivery_phase_timings
    ADD CONSTRAINT uq_delivery_phase_timings_task_phase UNIQUE (task_id, phase);


--
-- Name: delivery_repos uq_delivery_repos_project_name; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.delivery_repos
    ADD CONSTRAINT uq_delivery_repos_project_name UNIQUE (project_id, name);


--
-- Name: delivery_tasks uq_delivery_tasks_id_project; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.delivery_tasks
    ADD CONSTRAINT uq_delivery_tasks_id_project UNIQUE (id, project_id);


--
-- Name: delivery_tasks uq_delivery_tasks_project_issue; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.delivery_tasks
    ADD CONSTRAINT uq_delivery_tasks_project_issue UNIQUE (project_id, issue_key);


--
-- Name: github_app_installations uq_github_app_installations_installation; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.github_app_installations
    ADD CONSTRAINT uq_github_app_installations_installation UNIQUE (installation_id);


--
-- Name: github_webhook_deliveries uq_github_webhook_deliveries_delivery; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.github_webhook_deliveries
    ADD CONSTRAINT uq_github_webhook_deliveries_delivery UNIQUE (delivery_id);


--
-- Name: org_integrations uq_org_integrations; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.org_integrations
    ADD CONSTRAINT uq_org_integrations UNIQUE (org_id, integration);


--
-- Name: org_invitation_projects uq_org_invitation_projects; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.org_invitation_projects
    ADD CONSTRAINT uq_org_invitation_projects UNIQUE (invitation_id, project_id);


--
-- Name: org_invitations uq_org_invitations_token; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.org_invitations
    ADD CONSTRAINT uq_org_invitations_token UNIQUE (token_hash);


--
-- Name: org_members uq_org_members_org_user; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.org_members
    ADD CONSTRAINT uq_org_members_org_user UNIQUE (org_id, user_id);


--
-- Name: organizations uq_organizations_slug; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.organizations
    ADD CONSTRAINT uq_organizations_slug UNIQUE (slug);


--
-- Name: project_members uq_project_members_project_member; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.project_members
    ADD CONSTRAINT uq_project_members_project_member UNIQUE (project_id, member_id);


--
-- Name: projects uq_projects_org_key; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.projects
    ADD CONSTRAINT uq_projects_org_key UNIQUE (org_id, key);


--
-- Name: projects uq_projects_storage_key; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.projects
    ADD CONSTRAINT uq_projects_storage_key UNIQUE (storage_key);


--
-- Name: delivery_qa_clarifications uq_qa_clarification_round; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.delivery_qa_clarifications
    ADD CONSTRAINT uq_qa_clarification_round UNIQUE (task_id, round_no);


--
-- Name: session_prompts uq_session_prompts_execution; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.session_prompts
    ADD CONSTRAINT uq_session_prompts_execution UNIQUE (execution_id);


--
-- Name: settings uq_settings_level_key; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.settings
    ADD CONSTRAINT uq_settings_level_key UNIQUE NULLS NOT DISTINCT (key, org_id, project_id);


--
-- Name: source_items uq_source_items_source; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.source_items
    ADD CONSTRAINT uq_source_items_source UNIQUE (snapshot_id, source_id);


--
-- Name: source_snapshots uq_source_snapshots_id_project; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.source_snapshots
    ADD CONSTRAINT uq_source_snapshots_id_project UNIQUE (id, project_id);


--
-- Name: source_snapshots uq_source_snapshots_number; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.source_snapshots
    ADD CONSTRAINT uq_source_snapshots_number UNIQUE (task_id, number);


--
-- Name: task_bugs uq_task_bugs_key; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.task_bugs
    ADD CONSTRAINT uq_task_bugs_key UNIQUE (project_id, bug_key);


--
-- Name: task_link_rejections uq_task_link_rejections; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.task_link_rejections
    ADD CONSTRAINT uq_task_link_rejections UNIQUE (task_id, provider, external_id);


--
-- Name: task_links uq_task_links_item; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.task_links
    ADD CONSTRAINT uq_task_links_item UNIQUE (project_id, provider, external_id);


--
-- Name: task_prompts uq_task_prompts_version; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.task_prompts
    ADD CONSTRAINT uq_task_prompts_version UNIQUE (task_id, prompt_key, version);


--
-- Name: task_settings uq_task_settings_version; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.task_settings
    ADD CONSTRAINT uq_task_settings_version UNIQUE (task_id, version);


--
-- Name: user_identities uq_user_identities_subject; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.user_identities
    ADD CONSTRAINT uq_user_identities_subject UNIQUE (provider, subject);


--
-- Name: user_identities uq_user_identities_user_provider; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.user_identities
    ADD CONSTRAINT uq_user_identities_user_provider UNIQUE (user_id, provider);


--
-- Name: user_project_tokens uq_user_project_tokens; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.user_project_tokens
    ADD CONSTRAINT uq_user_project_tokens UNIQUE (user_id, project_id);


--
-- Name: user_email_tokens user_email_tokens_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.user_email_tokens
    ADD CONSTRAINT user_email_tokens_pkey PRIMARY KEY (id);


--
-- Name: user_email_tokens user_email_tokens_token_hash_key; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.user_email_tokens
    ADD CONSTRAINT user_email_tokens_token_hash_key UNIQUE (token_hash);


--
-- Name: user_identities user_identities_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.user_identities
    ADD CONSTRAINT user_identities_pkey PRIMARY KEY (id);


--
-- Name: user_project_tokens user_project_tokens_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.user_project_tokens
    ADD CONSTRAINT user_project_tokens_pkey PRIMARY KEY (id);


--
-- Name: users users_email_key; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.users
    ADD CONSTRAINT users_email_key UNIQUE (email);


--
-- Name: users users_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.users
    ADD CONSTRAINT users_pkey PRIMARY KEY (id);


--
-- Name: idx_audit_logs_org_timestamp; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_audit_logs_org_timestamp ON public.audit_logs USING btree (org_id, "timestamp");


--
-- Name: idx_audit_logs_target; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_audit_logs_target ON public.audit_logs USING btree (target_entity, target_id);


--
-- Name: idx_audit_logs_timestamp; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_audit_logs_timestamp ON public.audit_logs USING btree ("timestamp" DESC);


--
-- Name: idx_audit_logs_username; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_audit_logs_username ON public.audit_logs USING btree (username);


--
-- Name: idx_chat_messages_chat; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_chat_messages_chat ON public.chat_messages USING btree (chat_id);


--
-- Name: idx_chats_project; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_chats_project ON public.chats USING btree (project_id);


--
-- Name: idx_chats_task; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_chats_task ON public.chats USING btree (task_id);


--
-- Name: idx_delivery_agents_project; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_delivery_agents_project ON public.delivery_agents USING btree (project_id);


--
-- Name: idx_delivery_agents_token_hash; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_delivery_agents_token_hash ON public.delivery_agents USING btree (token_hash);


--
-- Name: idx_delivery_bug_fix_feedback_bug_fix; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_delivery_bug_fix_feedback_bug_fix ON public.delivery_bug_fix_feedback USING btree (bug_fix_id);


--
-- Name: idx_delivery_bug_fix_prs_bug_fix; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_delivery_bug_fix_prs_bug_fix ON public.delivery_bug_fix_prs USING btree (bug_fix_id);


--
-- Name: idx_delivery_bug_fix_prs_project; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_delivery_bug_fix_prs_project ON public.delivery_bug_fix_prs USING btree (project_id);


--
-- Name: idx_delivery_bug_fixes_project_status; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_delivery_bug_fixes_project_status ON public.delivery_bug_fixes USING btree (project_id, status);


--
-- Name: idx_delivery_bug_fixes_task; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_delivery_bug_fixes_task ON public.delivery_bug_fixes USING btree (task_id);


--
-- Name: idx_delivery_insights_task; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_delivery_insights_task ON public.delivery_insights USING btree (task_id);


--
-- Name: idx_delivery_repo_targets_task; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_delivery_repo_targets_task ON public.delivery_repo_targets USING btree (task_id);


--
-- Name: idx_delivery_repos_project; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_delivery_repos_project ON public.delivery_repos USING btree (project_id);


--
-- Name: idx_delivery_tasks_project; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_delivery_tasks_project ON public.delivery_tasks USING btree (project_id);


--
-- Name: idx_jira_handovers_task_started; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_jira_handovers_task_started ON public.jira_handovers USING btree (task_id, started_at DESC);


--
-- Name: idx_phase_executions_project_state; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_phase_executions_project_state ON public.phase_executions USING btree (project_id, state);


--
-- Name: idx_phase_executions_state; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_phase_executions_state ON public.phase_executions USING btree (state);


--
-- Name: idx_phase_executions_task; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_phase_executions_task ON public.phase_executions USING btree (task_id);


--
-- Name: idx_qa_clarifications_task; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_qa_clarifications_task ON public.delivery_qa_clarifications USING btree (task_id);


--
-- Name: idx_refresh_tokens_expires; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_refresh_tokens_expires ON public.refresh_tokens USING btree (expires_at);


--
-- Name: idx_refresh_tokens_session; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_refresh_tokens_session ON public.refresh_tokens USING btree (session_id);


--
-- Name: idx_refresh_tokens_user; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_refresh_tokens_user ON public.refresh_tokens USING btree (user_id);


--
-- Name: idx_slack_questions_ref; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_slack_questions_ref ON public.slack_questions USING btree (ref_id);


--
-- Name: idx_source_snapshots_project_status; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_source_snapshots_project_status ON public.source_snapshots USING btree (project_id, status);


--
-- Name: idx_task_log_archive_task; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_task_log_archive_task ON public.delivery_task_log_archive USING btree (task_id);


--
-- Name: idx_task_slack_channels_channel; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_task_slack_channels_channel ON public.task_slack_channels USING btree (channel_id);


--
-- Name: ix_github_app_installations_org; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX ix_github_app_installations_org ON public.github_app_installations USING btree (org_id);


--
-- Name: ix_github_webhook_deliveries_installation; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX ix_github_webhook_deliveries_installation ON public.github_webhook_deliveries USING btree (installation_id, received_at);


--
-- Name: ix_github_webhook_deliveries_received; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX ix_github_webhook_deliveries_received ON public.github_webhook_deliveries USING btree (received_at);


--
-- Name: ix_org_invitation_projects_project; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX ix_org_invitation_projects_project ON public.org_invitation_projects USING btree (project_id);


--
-- Name: ix_org_invitations_email_open; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX ix_org_invitations_email_open ON public.org_invitations USING btree (lower((email)::text)) WHERE ((status)::text = 'PENDING'::text);


--
-- Name: ix_org_invitations_org; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX ix_org_invitations_org ON public.org_invitations USING btree (org_id);


--
-- Name: ix_org_members_user; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX ix_org_members_user ON public.org_members USING btree (user_id);


--
-- Name: ix_research_conflicts_task; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX ix_research_conflicts_task ON public.research_conflicts USING btree (task_id, created_at);


--
-- Name: ix_task_bugs_task; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX ix_task_bugs_task ON public.task_bugs USING btree (task_id);


--
-- Name: ix_task_links_task; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX ix_task_links_task ON public.task_links USING btree (task_id);


--
-- Name: ix_user_email_tokens_user_purpose; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX ix_user_email_tokens_user_purpose ON public.user_email_tokens USING btree (user_id, purpose);


--
-- Name: ix_user_project_tokens_project; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX ix_user_project_tokens_project ON public.user_project_tokens USING btree (project_id);


--
-- Name: uq_claude_credit_pauses_open; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX uq_claude_credit_pauses_open ON public.claude_credit_pauses USING btree (org_id, token_fingerprint) WHERE (resumed_at IS NULL);


--
-- Name: uq_jira_handovers_running; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX uq_jira_handovers_running ON public.jira_handovers USING btree (task_id) WHERE ((state)::text = 'RUNNING'::text);


--
-- Name: uq_org_invitations_open; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX uq_org_invitations_open ON public.org_invitations USING btree (org_id, lower((email)::text)) WHERE ((status)::text = 'PENDING'::text);


--
-- Name: uq_prompt_templates_org; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX uq_prompt_templates_org ON public.prompt_templates USING btree (org_id, prompt_key, version) WHERE (project_id IS NULL);


--
-- Name: uq_prompt_templates_project; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX uq_prompt_templates_project ON public.prompt_templates USING btree (project_id, prompt_key, version) WHERE (project_id IS NOT NULL);


--
-- Name: uq_slack_questions_message; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX uq_slack_questions_message ON public.slack_questions USING btree (channel_id, message_ts);


--
-- Name: uq_source_snapshots_active; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX uq_source_snapshots_active ON public.source_snapshots USING btree (task_id) WHERE ((status)::text = ANY (ARRAY[('QUEUED'::character varying)::text, ('COLLECTING'::character varying)::text]));


--
-- Name: uq_task_links_one_primary; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX uq_task_links_one_primary ON public.task_links USING btree (task_id) WHERE is_primary;


--
-- Name: uq_task_slack_channels_open; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX uq_task_slack_channels_open ON public.task_slack_channels USING btree (task_id) WHERE (archived_at IS NULL);


--
-- Name: uq_users_email_lower; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX uq_users_email_lower ON public.users USING btree (lower((email)::text));


--
-- Name: audit_logs audit_logs_org_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.audit_logs
    ADD CONSTRAINT audit_logs_org_id_fkey FOREIGN KEY (org_id) REFERENCES public.organizations(id) ON DELETE SET NULL;


--
-- Name: audit_logs audit_logs_project_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.audit_logs
    ADD CONSTRAINT audit_logs_project_id_fkey FOREIGN KEY (project_id) REFERENCES public.projects(id) ON DELETE SET NULL;


--
-- Name: chat_messages chat_messages_project_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.chat_messages
    ADD CONSTRAINT chat_messages_project_id_fkey FOREIGN KEY (project_id) REFERENCES public.projects(id) ON DELETE CASCADE;


--
-- Name: chats chats_project_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.chats
    ADD CONSTRAINT chats_project_id_fkey FOREIGN KEY (project_id) REFERENCES public.projects(id) ON DELETE CASCADE;


--
-- Name: claude_credit_pauses claude_credit_pauses_org_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.claude_credit_pauses
    ADD CONSTRAINT claude_credit_pauses_org_id_fkey FOREIGN KEY (org_id) REFERENCES public.organizations(id) ON DELETE CASCADE;


--
-- Name: claude_credit_pauses claude_credit_pauses_project_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.claude_credit_pauses
    ADD CONSTRAINT claude_credit_pauses_project_id_fkey FOREIGN KEY (project_id) REFERENCES public.projects(id) ON DELETE CASCADE;


--
-- Name: claude_credit_pauses claude_credit_pauses_resumed_by_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.claude_credit_pauses
    ADD CONSTRAINT claude_credit_pauses_resumed_by_fkey FOREIGN KEY (resumed_by) REFERENCES public.users(id) ON DELETE SET NULL;


--
-- Name: delivery_agents delivery_agents_project_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.delivery_agents
    ADD CONSTRAINT delivery_agents_project_id_fkey FOREIGN KEY (project_id) REFERENCES public.projects(id) ON DELETE CASCADE;


--
-- Name: delivery_bug_fix_feedback delivery_bug_fix_feedback_project_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.delivery_bug_fix_feedback
    ADD CONSTRAINT delivery_bug_fix_feedback_project_id_fkey FOREIGN KEY (project_id) REFERENCES public.projects(id) ON DELETE CASCADE;


--
-- Name: delivery_bug_fix_prs delivery_bug_fix_prs_project_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.delivery_bug_fix_prs
    ADD CONSTRAINT delivery_bug_fix_prs_project_id_fkey FOREIGN KEY (project_id) REFERENCES public.projects(id) ON DELETE CASCADE;


--
-- Name: delivery_bug_fixes delivery_bug_fixes_project_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.delivery_bug_fixes
    ADD CONSTRAINT delivery_bug_fixes_project_id_fkey FOREIGN KEY (project_id) REFERENCES public.projects(id) ON DELETE CASCADE;


--
-- Name: delivery_feedback delivery_feedback_project_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.delivery_feedback
    ADD CONSTRAINT delivery_feedback_project_id_fkey FOREIGN KEY (project_id) REFERENCES public.projects(id) ON DELETE CASCADE;


--
-- Name: delivery_insights delivery_insights_project_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.delivery_insights
    ADD CONSTRAINT delivery_insights_project_id_fkey FOREIGN KEY (project_id) REFERENCES public.projects(id) ON DELETE CASCADE;


--
-- Name: delivery_phase_timings delivery_phase_timings_project_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.delivery_phase_timings
    ADD CONSTRAINT delivery_phase_timings_project_id_fkey FOREIGN KEY (project_id) REFERENCES public.projects(id) ON DELETE CASCADE;


--
-- Name: delivery_qa_clarifications delivery_qa_clarifications_project_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.delivery_qa_clarifications
    ADD CONSTRAINT delivery_qa_clarifications_project_id_fkey FOREIGN KEY (project_id) REFERENCES public.projects(id) ON DELETE CASCADE;


--
-- Name: delivery_repo_targets delivery_repo_targets_project_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.delivery_repo_targets
    ADD CONSTRAINT delivery_repo_targets_project_id_fkey FOREIGN KEY (project_id) REFERENCES public.projects(id) ON DELETE CASCADE;


--
-- Name: delivery_repos delivery_repos_project_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.delivery_repos
    ADD CONSTRAINT delivery_repos_project_id_fkey FOREIGN KEY (project_id) REFERENCES public.projects(id) ON DELETE CASCADE;


--
-- Name: delivery_task_log_archive delivery_task_log_archive_project_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.delivery_task_log_archive
    ADD CONSTRAINT delivery_task_log_archive_project_id_fkey FOREIGN KEY (project_id) REFERENCES public.projects(id) ON DELETE CASCADE;


--
-- Name: delivery_tasks delivery_tasks_project_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.delivery_tasks
    ADD CONSTRAINT delivery_tasks_project_id_fkey FOREIGN KEY (project_id) REFERENCES public.projects(id) ON DELETE CASCADE;


--
-- Name: delivery_bug_fix_feedback fk_bug_fix_feedback_fix_project; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.delivery_bug_fix_feedback
    ADD CONSTRAINT fk_bug_fix_feedback_fix_project FOREIGN KEY (bug_fix_id, project_id) REFERENCES public.delivery_bug_fixes(id, project_id) ON DELETE CASCADE;


--
-- Name: delivery_bug_fix_prs fk_bug_fix_prs_fix_project; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.delivery_bug_fix_prs
    ADD CONSTRAINT fk_bug_fix_prs_fix_project FOREIGN KEY (bug_fix_id, project_id) REFERENCES public.delivery_bug_fixes(id, project_id) ON DELETE CASCADE;


--
-- Name: delivery_bug_fixes fk_bug_fixes_task_project; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.delivery_bug_fixes
    ADD CONSTRAINT fk_bug_fixes_task_project FOREIGN KEY (task_id, project_id) REFERENCES public.delivery_tasks(id, project_id) ON DELETE CASCADE;


--
-- Name: chat_messages fk_chat_messages_chat; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.chat_messages
    ADD CONSTRAINT fk_chat_messages_chat FOREIGN KEY (chat_id) REFERENCES public.chats(id) ON DELETE CASCADE;


--
-- Name: chat_messages fk_chat_messages_chat_project; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.chat_messages
    ADD CONSTRAINT fk_chat_messages_chat_project FOREIGN KEY (chat_id, project_id) REFERENCES public.chats(id, project_id) ON DELETE CASCADE;


--
-- Name: chats fk_chats_task; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.chats
    ADD CONSTRAINT fk_chats_task FOREIGN KEY (task_id) REFERENCES public.delivery_tasks(id) ON DELETE CASCADE;


--
-- Name: chats fk_chats_task_project; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.chats
    ADD CONSTRAINT fk_chats_task_project FOREIGN KEY (task_id, project_id) REFERENCES public.delivery_tasks(id, project_id) ON DELETE CASCADE;


--
-- Name: delivery_bug_fix_feedback fk_delivery_bug_fix_feedback_bug_fix; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.delivery_bug_fix_feedback
    ADD CONSTRAINT fk_delivery_bug_fix_feedback_bug_fix FOREIGN KEY (bug_fix_id) REFERENCES public.delivery_bug_fixes(id) ON DELETE CASCADE;


--
-- Name: delivery_bug_fix_prs fk_delivery_bug_fix_prs_bug_fix; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.delivery_bug_fix_prs
    ADD CONSTRAINT fk_delivery_bug_fix_prs_bug_fix FOREIGN KEY (bug_fix_id) REFERENCES public.delivery_bug_fixes(id) ON DELETE CASCADE;


--
-- Name: delivery_bug_fixes fk_delivery_bug_fixes_task; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.delivery_bug_fixes
    ADD CONSTRAINT fk_delivery_bug_fixes_task FOREIGN KEY (task_id) REFERENCES public.delivery_tasks(id) ON DELETE CASCADE;


--
-- Name: delivery_feedback fk_delivery_feedback_task; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.delivery_feedback
    ADD CONSTRAINT fk_delivery_feedback_task FOREIGN KEY (task_id) REFERENCES public.delivery_tasks(id) ON DELETE CASCADE;


--
-- Name: delivery_insights fk_delivery_insights_task; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.delivery_insights
    ADD CONSTRAINT fk_delivery_insights_task FOREIGN KEY (task_id) REFERENCES public.delivery_tasks(id) ON DELETE CASCADE;


--
-- Name: delivery_phase_timings fk_delivery_phase_timings_task; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.delivery_phase_timings
    ADD CONSTRAINT fk_delivery_phase_timings_task FOREIGN KEY (task_id) REFERENCES public.delivery_tasks(id) ON DELETE CASCADE;


--
-- Name: delivery_repo_targets fk_delivery_repo_targets_task; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.delivery_repo_targets
    ADD CONSTRAINT fk_delivery_repo_targets_task FOREIGN KEY (task_id) REFERENCES public.delivery_tasks(id) ON DELETE CASCADE;


--
-- Name: delivery_feedback fk_feedback_task_project; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.delivery_feedback
    ADD CONSTRAINT fk_feedback_task_project FOREIGN KEY (task_id, project_id) REFERENCES public.delivery_tasks(id, project_id) ON DELETE CASCADE;


--
-- Name: delivery_insights fk_insights_task_project; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.delivery_insights
    ADD CONSTRAINT fk_insights_task_project FOREIGN KEY (task_id, project_id) REFERENCES public.delivery_tasks(id, project_id) ON DELETE CASCADE;


--
-- Name: jira_handovers fk_jira_handovers_task; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.jira_handovers
    ADD CONSTRAINT fk_jira_handovers_task FOREIGN KEY (task_id) REFERENCES public.delivery_tasks(id) ON DELETE CASCADE;


--
-- Name: jira_handovers fk_jira_handovers_task_project; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.jira_handovers
    ADD CONSTRAINT fk_jira_handovers_task_project FOREIGN KEY (task_id, project_id) REFERENCES public.delivery_tasks(id, project_id) ON DELETE CASCADE;


--
-- Name: delivery_task_log_archive fk_log_archive_task_project; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.delivery_task_log_archive
    ADD CONSTRAINT fk_log_archive_task_project FOREIGN KEY (task_id, project_id) REFERENCES public.delivery_tasks(id, project_id) ON DELETE CASCADE;


--
-- Name: delivery_phase_timings fk_phase_timings_task_project; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.delivery_phase_timings
    ADD CONSTRAINT fk_phase_timings_task_project FOREIGN KEY (task_id, project_id) REFERENCES public.delivery_tasks(id, project_id) ON DELETE CASCADE;


--
-- Name: delivery_qa_clarifications fk_qa_clarification_task; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.delivery_qa_clarifications
    ADD CONSTRAINT fk_qa_clarification_task FOREIGN KEY (task_id) REFERENCES public.delivery_tasks(id) ON DELETE CASCADE;


--
-- Name: delivery_qa_clarifications fk_qa_clarifications_task_project; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.delivery_qa_clarifications
    ADD CONSTRAINT fk_qa_clarifications_task_project FOREIGN KEY (task_id, project_id) REFERENCES public.delivery_tasks(id, project_id) ON DELETE CASCADE;


--
-- Name: refresh_tokens fk_refresh_tokens_user; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.refresh_tokens
    ADD CONSTRAINT fk_refresh_tokens_user FOREIGN KEY (user_id) REFERENCES public.users(id) ON DELETE CASCADE;


--
-- Name: delivery_repo_targets fk_repo_targets_task_project; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.delivery_repo_targets
    ADD CONSTRAINT fk_repo_targets_task_project FOREIGN KEY (task_id, project_id) REFERENCES public.delivery_tasks(id, project_id) ON DELETE CASCADE;


--
-- Name: research_conflicts fk_research_conflicts_task; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.research_conflicts
    ADD CONSTRAINT fk_research_conflicts_task FOREIGN KEY (task_id) REFERENCES public.delivery_tasks(id) ON DELETE CASCADE;


--
-- Name: research_conflicts fk_research_conflicts_task_project; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.research_conflicts
    ADD CONSTRAINT fk_research_conflicts_task_project FOREIGN KEY (task_id, project_id) REFERENCES public.delivery_tasks(id, project_id) ON DELETE CASCADE;


--
-- Name: slack_questions fk_slack_questions_project; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.slack_questions
    ADD CONSTRAINT fk_slack_questions_project FOREIGN KEY (project_id) REFERENCES public.projects(id) ON DELETE CASCADE;


--
-- Name: slack_questions fk_slack_questions_task; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.slack_questions
    ADD CONSTRAINT fk_slack_questions_task FOREIGN KEY (task_id) REFERENCES public.delivery_tasks(id) ON DELETE CASCADE;


--
-- Name: slack_questions fk_slack_questions_task_project; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.slack_questions
    ADD CONSTRAINT fk_slack_questions_task_project FOREIGN KEY (task_id, project_id) REFERENCES public.delivery_tasks(id, project_id) ON DELETE CASCADE;


--
-- Name: task_snapshot_reading fk_snapshot_reading_task_project; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.task_snapshot_reading
    ADD CONSTRAINT fk_snapshot_reading_task_project FOREIGN KEY (task_id, project_id) REFERENCES public.delivery_tasks(id, project_id) ON DELETE CASCADE;


--
-- Name: source_items fk_source_items_snapshot; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.source_items
    ADD CONSTRAINT fk_source_items_snapshot FOREIGN KEY (snapshot_id) REFERENCES public.source_snapshots(id) ON DELETE CASCADE;


--
-- Name: source_items fk_source_items_snapshot_project; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.source_items
    ADD CONSTRAINT fk_source_items_snapshot_project FOREIGN KEY (snapshot_id, project_id) REFERENCES public.source_snapshots(id, project_id) ON DELETE CASCADE;


--
-- Name: source_snapshots fk_source_snapshots_task; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.source_snapshots
    ADD CONSTRAINT fk_source_snapshots_task FOREIGN KEY (task_id) REFERENCES public.delivery_tasks(id) ON DELETE CASCADE;


--
-- Name: source_snapshots fk_source_snapshots_task_project; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.source_snapshots
    ADD CONSTRAINT fk_source_snapshots_task_project FOREIGN KEY (task_id, project_id) REFERENCES public.delivery_tasks(id, project_id) ON DELETE CASCADE;


--
-- Name: task_bugs fk_task_bugs_task_project; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.task_bugs
    ADD CONSTRAINT fk_task_bugs_task_project FOREIGN KEY (task_id, project_id) REFERENCES public.delivery_tasks(id, project_id) ON DELETE CASCADE;


--
-- Name: task_link_rejections fk_task_link_rejections_task_project; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.task_link_rejections
    ADD CONSTRAINT fk_task_link_rejections_task_project FOREIGN KEY (task_id, project_id) REFERENCES public.delivery_tasks(id, project_id) ON DELETE CASCADE;


--
-- Name: task_links fk_task_links_task_project; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.task_links
    ADD CONSTRAINT fk_task_links_task_project FOREIGN KEY (task_id, project_id) REFERENCES public.delivery_tasks(id, project_id) ON DELETE CASCADE;


--
-- Name: delivery_task_log_archive fk_task_log_archive_task; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.delivery_task_log_archive
    ADD CONSTRAINT fk_task_log_archive_task FOREIGN KEY (task_id) REFERENCES public.delivery_tasks(id) ON DELETE CASCADE;


--
-- Name: task_prompts fk_task_prompts_task; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.task_prompts
    ADD CONSTRAINT fk_task_prompts_task FOREIGN KEY (task_id) REFERENCES public.delivery_tasks(id) ON DELETE CASCADE;


--
-- Name: task_prompts fk_task_prompts_task_project; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.task_prompts
    ADD CONSTRAINT fk_task_prompts_task_project FOREIGN KEY (task_id, project_id) REFERENCES public.delivery_tasks(id, project_id) ON DELETE CASCADE;


--
-- Name: task_settings fk_task_settings_task; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.task_settings
    ADD CONSTRAINT fk_task_settings_task FOREIGN KEY (task_id) REFERENCES public.delivery_tasks(id) ON DELETE CASCADE;


--
-- Name: task_settings fk_task_settings_task_project; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.task_settings
    ADD CONSTRAINT fk_task_settings_task_project FOREIGN KEY (task_id, project_id) REFERENCES public.delivery_tasks(id, project_id) ON DELETE CASCADE;


--
-- Name: task_slack_channels fk_task_slack_channels_project; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.task_slack_channels
    ADD CONSTRAINT fk_task_slack_channels_project FOREIGN KEY (project_id) REFERENCES public.projects(id) ON DELETE CASCADE;


--
-- Name: task_slack_channels fk_task_slack_channels_task; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.task_slack_channels
    ADD CONSTRAINT fk_task_slack_channels_task FOREIGN KEY (task_id) REFERENCES public.delivery_tasks(id) ON DELETE CASCADE;


--
-- Name: task_slack_channels fk_task_slack_channels_task_project; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.task_slack_channels
    ADD CONSTRAINT fk_task_slack_channels_task_project FOREIGN KEY (task_id, project_id) REFERENCES public.delivery_tasks(id, project_id) ON DELETE CASCADE;


--
-- Name: task_snapshot_reading fk_task_snapshot_reading_task; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.task_snapshot_reading
    ADD CONSTRAINT fk_task_snapshot_reading_task FOREIGN KEY (task_id) REFERENCES public.delivery_tasks(id) ON DELETE CASCADE;


--
-- Name: user_roles fk_user_roles_role; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.user_roles
    ADD CONSTRAINT fk_user_roles_role FOREIGN KEY (role_id) REFERENCES public.roles(id) ON DELETE CASCADE;


--
-- Name: user_roles fk_user_roles_user; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.user_roles
    ADD CONSTRAINT fk_user_roles_user FOREIGN KEY (user_id) REFERENCES public.users(id) ON DELETE CASCADE;


--
-- Name: github_app_installations github_app_installations_org_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.github_app_installations
    ADD CONSTRAINT github_app_installations_org_id_fkey FOREIGN KEY (org_id) REFERENCES public.organizations(id) ON DELETE CASCADE;


--
-- Name: jira_handovers jira_handovers_project_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.jira_handovers
    ADD CONSTRAINT jira_handovers_project_id_fkey FOREIGN KEY (project_id) REFERENCES public.projects(id) ON DELETE CASCADE;


--
-- Name: org_integrations org_integrations_enabled_by_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.org_integrations
    ADD CONSTRAINT org_integrations_enabled_by_fkey FOREIGN KEY (enabled_by) REFERENCES public.users(id) ON DELETE SET NULL;


--
-- Name: org_integrations org_integrations_org_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.org_integrations
    ADD CONSTRAINT org_integrations_org_id_fkey FOREIGN KEY (org_id) REFERENCES public.organizations(id) ON DELETE CASCADE;


--
-- Name: org_invitation_project_roles org_invitation_project_roles_invitation_project_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.org_invitation_project_roles
    ADD CONSTRAINT org_invitation_project_roles_invitation_project_id_fkey FOREIGN KEY (invitation_project_id) REFERENCES public.org_invitation_projects(id) ON DELETE CASCADE;


--
-- Name: org_invitation_project_roles org_invitation_project_roles_role_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.org_invitation_project_roles
    ADD CONSTRAINT org_invitation_project_roles_role_id_fkey FOREIGN KEY (role_id) REFERENCES public.roles(id);


--
-- Name: org_invitation_projects org_invitation_projects_invitation_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.org_invitation_projects
    ADD CONSTRAINT org_invitation_projects_invitation_id_fkey FOREIGN KEY (invitation_id) REFERENCES public.org_invitations(id) ON DELETE CASCADE;


--
-- Name: org_invitation_projects org_invitation_projects_project_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.org_invitation_projects
    ADD CONSTRAINT org_invitation_projects_project_id_fkey FOREIGN KEY (project_id) REFERENCES public.projects(id) ON DELETE CASCADE;


--
-- Name: org_invitations org_invitations_accepted_by_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.org_invitations
    ADD CONSTRAINT org_invitations_accepted_by_fkey FOREIGN KEY (accepted_by) REFERENCES public.users(id) ON DELETE SET NULL;


--
-- Name: org_invitations org_invitations_invited_by_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.org_invitations
    ADD CONSTRAINT org_invitations_invited_by_fkey FOREIGN KEY (invited_by) REFERENCES public.users(id) ON DELETE SET NULL;


--
-- Name: org_invitations org_invitations_org_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.org_invitations
    ADD CONSTRAINT org_invitations_org_id_fkey FOREIGN KEY (org_id) REFERENCES public.organizations(id) ON DELETE CASCADE;


--
-- Name: org_invitations org_invitations_role_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.org_invitations
    ADD CONSTRAINT org_invitations_role_id_fkey FOREIGN KEY (role_id) REFERENCES public.roles(id);


--
-- Name: org_invitations org_invitations_status_changed_by_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.org_invitations
    ADD CONSTRAINT org_invitations_status_changed_by_fkey FOREIGN KEY (status_changed_by) REFERENCES public.users(id) ON DELETE SET NULL;


--
-- Name: org_members org_members_invited_by_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.org_members
    ADD CONSTRAINT org_members_invited_by_fkey FOREIGN KEY (invited_by) REFERENCES public.users(id) ON DELETE SET NULL;


--
-- Name: org_members org_members_last_project_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.org_members
    ADD CONSTRAINT org_members_last_project_id_fkey FOREIGN KEY (last_project_id) REFERENCES public.projects(id) ON DELETE SET NULL;


--
-- Name: org_members org_members_org_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.org_members
    ADD CONSTRAINT org_members_org_id_fkey FOREIGN KEY (org_id) REFERENCES public.organizations(id) ON DELETE CASCADE;


--
-- Name: org_members org_members_role_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.org_members
    ADD CONSTRAINT org_members_role_id_fkey FOREIGN KEY (role_id) REFERENCES public.roles(id);


--
-- Name: org_members org_members_user_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.org_members
    ADD CONSTRAINT org_members_user_id_fkey FOREIGN KEY (user_id) REFERENCES public.users(id) ON DELETE CASCADE;


--
-- Name: organizations organizations_created_by_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.organizations
    ADD CONSTRAINT organizations_created_by_fkey FOREIGN KEY (created_by) REFERENCES public.users(id) ON DELETE SET NULL;


--
-- Name: organizations organizations_status_changed_by_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.organizations
    ADD CONSTRAINT organizations_status_changed_by_fkey FOREIGN KEY (status_changed_by) REFERENCES public.users(id) ON DELETE SET NULL;


--
-- Name: phase_executions phase_executions_project_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.phase_executions
    ADD CONSTRAINT phase_executions_project_id_fkey FOREIGN KEY (project_id) REFERENCES public.projects(id) ON DELETE CASCADE;


--
-- Name: project_member_roles project_member_roles_project_member_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.project_member_roles
    ADD CONSTRAINT project_member_roles_project_member_id_fkey FOREIGN KEY (project_member_id) REFERENCES public.project_members(id) ON DELETE CASCADE;


--
-- Name: project_member_roles project_member_roles_role_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.project_member_roles
    ADD CONSTRAINT project_member_roles_role_id_fkey FOREIGN KEY (role_id) REFERENCES public.roles(id);


--
-- Name: project_members project_members_added_by_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.project_members
    ADD CONSTRAINT project_members_added_by_fkey FOREIGN KEY (added_by) REFERENCES public.users(id) ON DELETE SET NULL;


--
-- Name: project_members project_members_member_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.project_members
    ADD CONSTRAINT project_members_member_id_fkey FOREIGN KEY (member_id) REFERENCES public.org_members(id) ON DELETE CASCADE;


--
-- Name: project_members project_members_project_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.project_members
    ADD CONSTRAINT project_members_project_id_fkey FOREIGN KEY (project_id) REFERENCES public.projects(id) ON DELETE CASCADE;


--
-- Name: projects projects_archived_by_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.projects
    ADD CONSTRAINT projects_archived_by_fkey FOREIGN KEY (archived_by) REFERENCES public.users(id) ON DELETE SET NULL;


--
-- Name: projects projects_created_by_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.projects
    ADD CONSTRAINT projects_created_by_fkey FOREIGN KEY (created_by) REFERENCES public.users(id) ON DELETE SET NULL;


--
-- Name: projects projects_org_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.projects
    ADD CONSTRAINT projects_org_id_fkey FOREIGN KEY (org_id) REFERENCES public.organizations(id) ON DELETE CASCADE;


--
-- Name: prompt_templates prompt_templates_created_by_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.prompt_templates
    ADD CONSTRAINT prompt_templates_created_by_fkey FOREIGN KEY (created_by) REFERENCES public.users(id) ON DELETE SET NULL;


--
-- Name: prompt_templates prompt_templates_org_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.prompt_templates
    ADD CONSTRAINT prompt_templates_org_id_fkey FOREIGN KEY (org_id) REFERENCES public.organizations(id) ON DELETE CASCADE;


--
-- Name: prompt_templates prompt_templates_project_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.prompt_templates
    ADD CONSTRAINT prompt_templates_project_id_fkey FOREIGN KEY (project_id) REFERENCES public.projects(id) ON DELETE CASCADE;


--
-- Name: research_conflicts research_conflicts_project_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.research_conflicts
    ADD CONSTRAINT research_conflicts_project_id_fkey FOREIGN KEY (project_id) REFERENCES public.projects(id) ON DELETE CASCADE;


--
-- Name: session_prompts session_prompts_execution_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.session_prompts
    ADD CONSTRAINT session_prompts_execution_id_fkey FOREIGN KEY (execution_id) REFERENCES public.phase_executions(id) ON DELETE CASCADE;


--
-- Name: session_prompts session_prompts_project_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.session_prompts
    ADD CONSTRAINT session_prompts_project_id_fkey FOREIGN KEY (project_id) REFERENCES public.projects(id) ON DELETE CASCADE;


--
-- Name: settings settings_org_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.settings
    ADD CONSTRAINT settings_org_id_fkey FOREIGN KEY (org_id) REFERENCES public.organizations(id) ON DELETE CASCADE;


--
-- Name: settings settings_project_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.settings
    ADD CONSTRAINT settings_project_id_fkey FOREIGN KEY (project_id) REFERENCES public.projects(id) ON DELETE CASCADE;


--
-- Name: source_items source_items_project_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.source_items
    ADD CONSTRAINT source_items_project_id_fkey FOREIGN KEY (project_id) REFERENCES public.projects(id) ON DELETE CASCADE;


--
-- Name: source_snapshots source_snapshots_project_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.source_snapshots
    ADD CONSTRAINT source_snapshots_project_id_fkey FOREIGN KEY (project_id) REFERENCES public.projects(id) ON DELETE CASCADE;


--
-- Name: task_key_sequences task_key_sequences_project_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.task_key_sequences
    ADD CONSTRAINT task_key_sequences_project_id_fkey FOREIGN KEY (project_id) REFERENCES public.projects(id) ON DELETE CASCADE;


--
-- Name: task_prompts task_prompts_project_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.task_prompts
    ADD CONSTRAINT task_prompts_project_id_fkey FOREIGN KEY (project_id) REFERENCES public.projects(id) ON DELETE CASCADE;


--
-- Name: task_settings task_settings_project_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.task_settings
    ADD CONSTRAINT task_settings_project_id_fkey FOREIGN KEY (project_id) REFERENCES public.projects(id) ON DELETE CASCADE;


--
-- Name: task_snapshot_reading task_snapshot_reading_project_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.task_snapshot_reading
    ADD CONSTRAINT task_snapshot_reading_project_id_fkey FOREIGN KEY (project_id) REFERENCES public.projects(id) ON DELETE CASCADE;


--
-- Name: user_email_tokens user_email_tokens_user_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.user_email_tokens
    ADD CONSTRAINT user_email_tokens_user_id_fkey FOREIGN KEY (user_id) REFERENCES public.users(id) ON DELETE CASCADE;


--
-- Name: user_identities user_identities_user_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.user_identities
    ADD CONSTRAINT user_identities_user_id_fkey FOREIGN KEY (user_id) REFERENCES public.users(id) ON DELETE CASCADE;


--
-- Name: user_project_tokens user_project_tokens_project_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.user_project_tokens
    ADD CONSTRAINT user_project_tokens_project_id_fkey FOREIGN KEY (project_id) REFERENCES public.projects(id) ON DELETE CASCADE;


--
-- Name: user_project_tokens user_project_tokens_user_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.user_project_tokens
    ADD CONSTRAINT user_project_tokens_user_id_fkey FOREIGN KEY (user_id) REFERENCES public.users(id) ON DELETE CASCADE;


--
-- Name: users users_last_project_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.users
    ADD CONSTRAINT users_last_project_id_fkey FOREIGN KEY (last_project_id) REFERENCES public.projects(id) ON DELETE SET NULL;


--
-- PostgreSQL database dump complete
--
