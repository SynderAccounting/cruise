package com.synder.cruise.delivery.needshuman.service

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.config.GitHubOrgName
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.needshuman.domain.BaselineMoment
import com.synder.cruise.delivery.needshuman.domain.NeedsHumanFlag
import com.synder.cruise.delivery.needshuman.domain.NeedsHumanReason
import com.synder.cruise.delivery.needshuman.domain.PrFileBaseline
import com.synder.cruise.delivery.needshuman.repository.PrFileBaselineRepository
import com.synder.cruise.delivery.service.PrUrls
import com.synder.cruise.delivery.service.TaskGitHubIdentityService
import com.synder.cruise.integration.github.GitHubClient
import mu.KotlinLogging
import org.springframework.stereotype.Component

private val logger = KotlinLogging.logger {}

/**
 * Stops a task whose pull request grew past its plan. The files a pull request changes when Implement is approved are its
 * baseline ([PrFileBaseline]) — for one already in Review, those of the first look; the review monitor's every look at a
 * pull request in Review weighs the files it changes now, and growth of more than the project's
 * [DeliverySettingKeys.PR_GROWTH_MAX_PERCENT] stops the task for a person, naming the new files. Letting Cruise go on
 * makes the files of that moment the baseline. The files the project leaves out are not counted ([CountedFiles]); a pull
 * request whose baseline counts none is never compared. A look reads the baseline's count alone, and asks GitHub for the
 * files only when the number its read of the pull request gave could be growth past the percent.
 */
@Component
class PrGrowthGuard(
    private val baselines: PrFileBaselineRepository,
    private val gitHubClient: GitHubClient,
    private val settings: DeliverySettingsResolver,
    private val needsHumanFlagsService: NeedsHumanFlagsService,
) : NeedsHumanContinuation {
    /** On entering Review: the files each of [task]'s open pull requests changes are its baseline. */
    fun takeBaselines(task: DeliveryTask) {
        val org = GitHubOrgName.of(settings) ?: return
        for (target in task.repoTargets) {
            val number = PrUrls.numberOf(target.prUrl) ?: continue
            files(task, org, target.repo, number)?.let { take(task, target.repo, number, it, BaselineMoment.IMPLEMENT_APPROVED) }
        }
    }

    /**
     * One look at [repo]'s pull request [prNumber] on [org], which changes [changedFiles] files as its read says (null when
     * the read did not say): the first takes its baseline, any other weighs it against the baseline.
     */
    fun check(
        task: DeliveryTask,
        org: String,
        repo: String,
        prNumber: Int,
        changedFiles: Int? = null,
    ) {
        val id = task.id ?: return
        val baseline = baselines.findFirstByTaskIdAndRepoAndPrNumberOrderByCreatedAtDesc(id, repo, prNumber)
        if (baseline == null) {
            files(task, org, repo, prNumber)?.let { take(task, repo, prNumber, it, BaselineMoment.FIRST_LOOK) }
            return
        }
        // A person let Cruise go on past this growth after the baseline was taken — and the new one could not be, then.
        val continued = needsHumanFlagsService.lastContinued(id, NeedsHumanReason.PR_GROWTH, repo, prNumber)
        if (continued != null && baseline.createdAt.isBefore(continued)) {
            files(task, org, repo, prNumber)?.let { take(task, repo, prNumber, it, BaselineMoment.LET_GO_ON) }
            return
        }
        val allowed = maxPercent()
        // The counted files are some of those it changes: no growth past the percent in all of them is none in those counted.
        if (changedFiles != null && (growthPercent(baseline.fileCount, changedFiles) ?: return) <= allowed) return
        val files = files(task, org, repo, prNumber) ?: return
        val growth = growthPercent(baseline.fileCount, files.size) ?: return
        if (growth <= allowed) return
        val before = baselines.findById(baseline.id).map { it.fileList().toSet() }.orElse(emptySet())
        val detail =
            "$repo #$prNumber changes ${files.size} files, ${baseline.fileCount} when ${baseline.takenWhen.words} " +
                "(+$growth%, more than the $allowed% allowed)." + newFiles(files - before)
        needsHumanFlagsService.raise(task, NeedsHumanReason.PR_GROWTH, detail, RAISED_BY, repo, prNumber)
    }

    /** A person let Cruise go on past a pull request's growth: the files it changes now are its baseline. */
    override fun onContinue(
        task: DeliveryTask,
        flag: NeedsHumanFlag,
    ) {
        if (flag.reason != NeedsHumanReason.PR_GROWTH) return
        val repo = flag.repo ?: return
        val number = flag.prNumber ?: return
        val org = GitHubOrgName.of(settings) ?: return
        files(task, org, repo, number)?.let { take(task, repo, number, it, BaselineMoment.LET_GO_ON) }
    }

    private fun maxPercent(): Int = settings.getInt(DeliverySettingKeys.PR_GROWTH_MAX_PERCENT, DEFAULT_MAX_PERCENT).coerceAtLeast(0)

    /** The files the pull request changes now, those the project leaves out not among them; null when GitHub could not be read. */
    private fun files(
        task: DeliveryTask,
        org: String,
        repo: String,
        number: Int,
    ): List<String>? {
        val listed =
            runCatching { TaskGitHubIdentityService.asPortal { gitHubClient.listPrFiles(org, repo, number) } }
                .onFailure { logger.warn { "${task.issueKey}: could not list the files of $repo #$number: ${it.message}" } }
                .getOrNull() ?: return null
        return CountedFiles(settings.getList(DeliverySettingKeys.PR_GROWTH_UNCOUNTED_PATHS, emptyList())).of(listed)
    }

    private fun take(
        task: DeliveryTask,
        repo: String,
        number: Int,
        files: List<String>,
        takenWhen: BaselineMoment,
    ) {
        baselines.save(PrFileBaseline(task.id!!, repo, number, files.joinToString("\n"), files.size, takenWhen))
        logger.info { "${task.issueKey}: $repo #$number baseline of ${files.size} files — ${takenWhen.words}" }
    }

    private fun newFiles(added: List<String>): String =
        if (added.isEmpty()) {
            ""
        } else {
            " New: " + added.take(SHOWN_FILES).joinToString(", ") + (if (added.size > SHOWN_FILES) ", and ${added.size - SHOWN_FILES} more." else ".")
        }

    companion object {
        const val DEFAULT_MAX_PERCENT = 50
        const val RAISED_BY = "the pull request growth guard"
        private const val SHOWN_FILES = 10

        /** How much [now] is above [base], in whole percent; null when the baseline counts no file, which nothing can grow by. */
        fun growthPercent(
            base: Int,
            now: Int,
        ): Int? = if (base <= 0) null else (now - base) * 100 / base
    }
}
