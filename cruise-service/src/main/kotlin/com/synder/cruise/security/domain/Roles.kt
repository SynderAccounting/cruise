package com.synder.cruise.security.domain

/**
 * The role names the portal knows, as constants rather than literals scattered across services, controllers
 * and one Liquibase seed. A role is a row in `roles`: a name the code checks for but nobody seeded can never
 * be held by anyone, which is exactly what happened to [LEAD].
 */
object Roles {
    /** The platform's administrator: the server's own settings and the admin panel. Nothing inside an organization. */
    const val ADMIN = "ADMIN"

    /**
     * Everything a developer has, plus what is trusted to a team lead: chat edit mode, the project's prompts, its DEVELOPER,
     * QA and PRODUCT_OWNER on its People page ([LEAD_ASSIGNABLE]), and the project's settings and connections as a
     * [PROJECT_MANAGER] has them. Nothing about people beyond that: no access to the project, no invitations, no project lifecycle.
     */
    const val LEAD = "LEAD"

    /** The baseline every account has, whatever else it holds. Accounts are created with it. */
    const val USER = "USER"

    /**
     * A shared demo account, whose password is public: it sees what it reaches — a project's settings too, which it holds
     * no role to read otherwise — and changes none of it ([DemoAccount]): no setting, prompt or agent, nothing of its own
     * profile, tokens or ways to sign in, no organization it leaves, makes or joins. Its project roles still act on tasks as
     * they would. Given by a platform admin, never to one.
     */
    const val DEMO = "DEMO"

    /** Drives tasks through the pipeline: their GitHub token is what the agent's pushes and PRs run under. */
    const val DEVELOPER = "DEVELOPER"

    /** Tests what the pipeline produced — the role Start QA belongs to. */
    const val QA = "QA"

    /**
     * A product owner or business analyst: makes tasks and takes them as far as Review — starts, approves and reworks the
     * phases before it, and chats. From Review on, held alone, it only looks
     * ([com.synder.cruise.delivery.service.TaskActionPermission]).
     */
    const val PRODUCT_OWNER = "PRODUCT_OWNER"

    /** Runs an organization: its projects, its people and their access, its connections. Held on the membership. */
    const val MANAGER = "MANAGER"

    /**
     * Runs one project: everything [LEAD] has there — the project's settings and connections among it, but the Claude
     * subscription and the AI engine keys, which stay the [MANAGER]'s — plus its people's access to it and every project
     * role, and invitations into the organization with access to this project alone. Granted per project, by a MANAGER or
     * another Project Manager of the project; never picked for oneself.
     */
    const val PROJECT_MANAGER = "PROJECT_MANAGER"

    /** The roles a person holds across the whole portal, whatever organization they belong to. */
    val PLATFORM_ROLES = setOf(ADMIN, USER, DEMO)

    /**
     * The roles a person holds in one project, granted per project: the allow-list every read of `project_member_roles`
     * goes through before a role becomes a request's right.
     */
    val PROJECT_ROLES = setOf(PROJECT_MANAGER, LEAD, DEVELOPER, QA, PRODUCT_OWNER)

    /**
     * The project roles that read and change the request's project's settings and test its connections, besides the
     * organization's [MANAGER]: the Claude subscription and the AI engine keys stay the MANAGER's.
     */
    val PROJECT_SETTINGS = setOf(PROJECT_MANAGER, LEAD)

    /**
     * The external agent API principal (everything under /api/agent). Granted in-filter to a machine
     * authenticated by a registry token — never seeded, never held by a person, never assignable.
     */
    const val AGENT = "AGENT"

    /**
     * The roles a project's [LEAD] switches on and off on its People page, for anyone with access to the project, themselves
     * included. [LEAD] and [PROJECT_MANAGER] are given by a Project Manager or an organization manager.
     */
    val LEAD_ASSIGNABLE = setOf(DEVELOPER, QA, PRODUCT_OWNER)
}
