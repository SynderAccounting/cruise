package com.synder.cruise.security.service

import mu.KotlinLogging
import org.quartz.DisallowConcurrentExecution
import org.quartz.Job
import org.quartz.JobExecutionContext
import org.springframework.stereotype.Component

private val logger = KotlinLogging.logger {}

/**
 * The daily sweep of the mailed links' tokens: deletes those that expired more than a week ago
 * ([EmailTokens.sweep]); marks EXPIRED the pending invitations past their expiry
 * ([InvitationService.expireOverdue]) — housekeeping, as every read treats them so already; their rows stay; and deletes
 * the refresh tokens past their expiry ([RefreshSessionsService.sweep]), which a sign-in deletes only for its own account.
 * All three tables are the platform's, not a project's, so it runs once and in no project.
 */
@Component
@DisallowConcurrentExecution
class EmailTokenSweepJob(
    private val tokens: EmailTokens,
    private val invitationService: InvitationService,
    private val refreshSessionsService: RefreshSessionsService,
) : Job {
    override fun execute(context: JobExecutionContext) {
        val deleted = tokens.sweep()
        if (deleted > 0) logger.info { "Deleted $deleted mailed link token(s) a week past their expiry" }
        val expired = invitationService.expireOverdue()
        if (expired > 0) logger.info { "Marked $expired invitation(s) past their expiry as expired" }
        val refreshTokens = refreshSessionsService.sweep()
        if (refreshTokens > 0) logger.info { "Deleted $refreshTokens refresh token(s) past their expiry" }
    }
}
