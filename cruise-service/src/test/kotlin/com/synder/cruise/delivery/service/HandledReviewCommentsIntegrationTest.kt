package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.repository.DeliveryRepoTargetRepository
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.integration.github.CiState
import com.synder.cruise.integration.github.GitHubClient
import com.synder.cruise.integration.github.GitHubPr
import com.synder.cruise.integration.github.GitHubReviewComment
import com.synder.cruise.integration.jira.JiraClient
import com.synder.cruise.tenancy.AsSeedProject
import java.util.UUID
import javax.sql.DataSource
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.ArgumentMatchers
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.`when`
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.context.bean.override.mockito.MockitoBean

private fun <T> eqTo(value: T): T = ArgumentMatchers.eq(value) ?: value

/**
 * The comments a pass of the review monitor handles, kept by id in the database: a row from before the ids, its ids null,
 * is seeded from its count by its first read, and a comment deleted afterwards shifts nothing. The comments are the
 * portal's own replies, which a pass sets aside without a session. Shares PrReviewMonitorIntegrationTest's context.
 */
@ExtendWith(AsSeedProject::class)
@SpringBootTest(properties = ["spring.quartz.auto-startup=false"])
@ActiveProfiles("test")
@Tag("integration")
class HandledReviewCommentsIntegrationTest {
    @Autowired lateinit var prReviewMonitorService: PrReviewMonitorService

    @Autowired lateinit var tasks: DeliveryTaskRepository

    @Autowired lateinit var targets: DeliveryRepoTargetRepository

    @Autowired lateinit var dataSource: DataSource

    @MockitoBean lateinit var gitHubClient: GitHubClient

    @MockitoBean lateinit var jiraClient: JiraClient

    private val jdbc by lazy { JdbcTemplate(dataSource) }

    @BeforeEach
    fun gitHub() {
        `when`(gitHubClient.getPr(anyString(), eqTo("backend"), eqTo(7))).thenReturn(
            GitHubPr(
                number = 7,
                title = "HRC",
                state = "open",
                headRef = "HRC-AI",
                baseRef = "production",
                user = "dev",
                assignees = listOf("dev"),
                mergeable = true,
            ),
        )
        `when`(gitHubClient.getCiState(anyString(), eqTo("backend"), anyString())).thenReturn(CiState.SUCCESS)
        `when`(gitHubClient.countUnresolvedReviewThreads(anyString(), eqTo("backend"), eqTo(7))).thenReturn(0)
        `when`(gitHubClient.changeRequestReviewers(anyString(), eqTo("backend"), eqTo(7))).thenReturn(emptyList())
        `when`(gitHubClient.listPrFiles(anyString(), eqTo("backend"), eqTo(7))).thenReturn(emptyList())
        `when`(gitHubClient.approvalLogins(anyString(), eqTo("backend"), eqTo(7))).thenReturn(listOf("alice"))
    }

    /** The repo targets go with the task: their task_id foreign key is ON DELETE CASCADE. */
    @AfterEach
    fun cleanUp() {
        jdbc.update("DELETE FROM delivery_tasks WHERE issue_key LIKE 'HRC-%'")
    }

    /** A REVIEW task whose one pull request is watched, as a row from before the ids: [counted] handled, no ids kept. */
    private fun watchedSinceBefore(counted: Int): UUID {
        val id =
            tasks
                .save(
                    DeliveryTask(
                        issueKey = "HRC-1",
                        summary = "s",
                        phases = "IMPLEMENT,REVIEW,PREPARATION,TESTING,TEST_RESULT",
                        phase = DeliveryPhase.REVIEW,
                        phaseStatus = PhaseStatus.WAITING_APPROVAL,
                        jiraStatus = "In Review",
                    ),
                ).id!!
        val target =
            targets
                .save(
                    DeliveryRepoTarget(
                        taskId = id,
                        repo = "backend",
                        branch = "HRC-AI",
                        prUrl = "https://github.com/acme-org/backend/pull/7",
                        reviewMonitorActive = true,
                        reviewersRequested = "alice",
                    ),
                ).id!!
        jdbc.update("UPDATE delivery_repo_targets SET review_comments_handled = ?, review_handled_comment_ids = NULL WHERE id = ?", counted, target)
        return target
    }

    private fun reply(id: Long) =
        GitHubReviewComment(id, "dev", "Fixed in abc$id: done ${PortalReplies.MARKER}", "src/Foo.kt", "2026-01-01T00:00:0${id}Z")

    private fun kept(target: UUID): Pair<String?, Int?> =
        jdbc.queryForObject(
            "SELECT review_handled_comment_ids, review_comments_handled FROM delivery_repo_targets WHERE id = ?",
            { rs, _ -> rs.getString(1) to rs.getInt(2) },
            target,
        )!!

    @Test
    fun `a row from before the ids is seeded from its count by its first read, and a comment deleted after it shifts nothing`() {
        val target = watchedSinceBefore(counted = 2)
        `when`(gitHubClient.getPrReviewComments(anyString(), eqTo("backend"), eqTo(7)))
            .thenReturn(listOf(reply(1), reply(2)), listOf(reply(2), reply(3)))

        prReviewMonitorService.checkActiveReviews()
        val seeded = kept(target)
        prReviewMonitorService.checkActiveReviews()

        assertThat(seeded).isEqualTo("1,2" to 2)
        assertThat(kept(target)).describedAs("the reply posted after the deletion is set aside, and the count still written").isEqualTo("1,2,3" to 2)
    }

    @Test
    fun `a row that counted none is seeded with none, kept as empty rather than null`() {
        val target = watchedSinceBefore(counted = 0)
        `when`(gitHubClient.getPrReviewComments(anyString(), eqTo("backend"), eqTo(7))).thenReturn(emptyList())

        prReviewMonitorService.checkActiveReviews()

        assertThat(kept(target)).isEqualTo(HandledReviewComments.NONE to 0)
    }
}
