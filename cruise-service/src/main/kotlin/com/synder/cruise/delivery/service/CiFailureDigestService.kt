package com.synder.cruise.delivery.service

import com.synder.cruise.integration.circleci.CircleCiClient
import com.synder.cruise.integration.circleci.FailedTest
import mu.KotlinLogging
import org.springframework.stereotype.Service

private val logger = KotlinLogging.logger {}

/**
 * What actually failed on a branch's CI, read from CircleCI and flattened for a fix-session prompt:
 * failed workflow/job names plus the failed tests with their assertion output. GitHub only says the
 * check is red — `gh run view --log-failed` works for Actions, but these repos build on CircleCI, so
 * without this the agent's first move is re-running whole suites locally to rediscover what CI
 * already knows.
 *
 * Best-effort by design: any refusal (no CIRCLECI_TOKEN, API error, no pipeline for the branch)
 * returns null and the prompt falls back to "investigate via gh pr checks" — a missing digest must
 * never cost the fix session itself.
 */
@Service
class CiFailureDigestService(
    private val circleCiClient: CircleCiClient,
) {
    fun forBranch(
        org: String,
        repo: String,
        branch: String,
    ): String? =
        try {
            val slug = circleCiClient.projectSlug(org, repo)
            // Newest pipeline only: that is the run the PR's red check points at. Older red pipelines
            // on the branch are history, and mixing their failures in would send the agent chasing
            // problems a later push already fixed.
            val pipeline = circleCiClient.getPipelines(slug, branch, limit = 1).firstOrNull()
            if (pipeline == null) {
                null
            } else {
                val failures =
                    circleCiClient
                        .getWorkflows(pipeline.id)
                        .filter { it.status in FAILED_WORKFLOW_STATUSES }
                        .flatMap { wf ->
                            circleCiClient
                                .getWorkflowJobs(wf.id)
                                .filter { it.status == "failed" }
                                .map { job ->
                                    val tests =
                                        job.jobNumber?.let {
                                            try {
                                                circleCiClient.getJobFailedTests(slug, it)
                                            } catch (e: Exception) {
                                                logger.debug { "No test results for $slug job ${job.name}: ${e.message}" }
                                                emptyList()
                                            }
                                        } ?: emptyList()
                                    JobFailure(workflow = wf.name, job = job.name, failedTests = tests)
                                }
                        }.take(MAX_JOBS)
                if (failures.isEmpty()) null else format(pipeline.number, branch, failures)
            }
        } catch (e: Exception) {
            logger.warn { "CI failure digest unavailable for $org/$repo@$branch: ${e.message}" }
            null
        }

    internal data class JobFailure(
        val workflow: String,
        val job: String,
        val failedTests: List<FailedTest>,
    )

    companion object {
        /** CircleCI workflow statuses that mean something in it went red. */
        private val FAILED_WORKFLOW_STATUSES = setOf("failed", "failing", "error")

        private const val MAX_JOBS = 4
        private const val MAX_TESTS_PER_JOB = 25
        private const val MAX_MESSAGE_CHARS = 500

        internal fun format(
            pipelineNumber: Long,
            branch: String,
            failures: List<JobFailure>,
        ): String =
            buildString {
                appendLine("CI FAILURE DETAILS (CircleCI pipeline #$pipelineNumber on $branch):")
                for (failure in failures) {
                    if (failure.failedTests.isEmpty()) {
                        // No test results is a statement about the job's SHAPE, not its health — the step
                        // itself failed (compile, lint, tooling), so the agent reproduces that check.
                        appendLine(
                            "- workflow \"${failure.workflow}\" / job \"${failure.job}\": FAILED — no test results " +
                                "reported; the job's own step failed (build/lint/tooling). Reproduce that check locally.",
                        )
                        continue
                    }
                    appendLine(
                        "- workflow \"${failure.workflow}\" / job \"${failure.job}\": FAILED — " +
                            "${failure.failedTests.size} failed test(s):",
                    )
                    for (test in failure.failedTests.take(MAX_TESTS_PER_JOB)) {
                        val qualified = listOfNotNull(test.classname, test.name).joinToString(" > ")
                        appendLine("  * $qualified")
                        test.message?.let { msg ->
                            val trimmed = if (msg.length > MAX_MESSAGE_CHARS) msg.take(MAX_MESSAGE_CHARS) + "…" else msg
                            trimmed.lines().filter { it.isNotBlank() }.forEach { appendLine("    $it") }
                        }
                    }
                    if (failure.failedTests.size > MAX_TESTS_PER_JOB) {
                        appendLine("  … and ${failure.failedTests.size - MAX_TESTS_PER_JOB} more failed test(s) in this job.")
                    }
                }
            }.trimEnd()
    }
}
