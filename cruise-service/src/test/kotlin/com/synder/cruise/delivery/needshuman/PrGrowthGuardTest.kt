package com.synder.cruise.delivery.needshuman

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.needshuman.domain.BaselineMoment
import com.synder.cruise.delivery.needshuman.domain.NeedsHumanFlag
import com.synder.cruise.delivery.needshuman.domain.NeedsHumanReason
import com.synder.cruise.delivery.needshuman.domain.PrFileBaseline
import com.synder.cruise.delivery.needshuman.repository.PrFileBaselineRepository
import com.synder.cruise.delivery.needshuman.repository.PrFileBaselineSummary
import com.synder.cruise.delivery.needshuman.service.NeedsHumanFlagsService
import com.synder.cruise.delivery.needshuman.service.PrGrowthGuard
import com.synder.cruise.integration.github.GitHubClient
import com.synder.cruise.shared.jpa.BaseEntity
import java.time.Instant
import java.util.Optional
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mockito
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions

/**
 * A pull request's files against its baseline: the first look takes it, growth past the project's percent stops the task. Files
 * the project leaves out are not counted, a look reads the baseline's count alone, and GitHub is asked for the files only when
 * the pull request could have grown past the percent.
 */
class PrGrowthGuardTest {
    private val baselines = Mockito.mock(PrFileBaselineRepository::class.java)
    private val gitHub = Mockito.mock(GitHubClient::class.java)
    private val settings = Mockito.mock(DeliverySettingsResolver::class.java)
    private val flags = Mockito.mock(NeedsHumanFlagsService::class.java)
    private val guard = PrGrowthGuard(baselines, gitHub, settings, flags)
    private val task = DeliveryTask(issueKey = "ACME-142", summary = "Refund memo").withId()

    init {
        Mockito.`when`(settings.getInt(DeliverySettingKeys.PR_GROWTH_MAX_PERCENT, PrGrowthGuard.DEFAULT_MAX_PERCENT)).thenReturn(50)
        Mockito.`when`(settings.getString(DeliverySettingKeys.GITHUB_ORG, "")).thenReturn("acme")
        Mockito.`when`(settings.getList(DeliverySettingKeys.PR_GROWTH_UNCOUNTED_PATHS, emptyList())).thenReturn(listOf("*.lock", "go.sum"))
    }

    private fun <T : BaseEntity> T.withId(): T =
        also {
            BaseEntity::class.java
                .getDeclaredField("id")
                .apply { isAccessible = true }
                .set(it, UUID.randomUUID())
        }

    private fun prHas(vararg files: String) {
        Mockito.`when`(gitHub.listPrFiles("acme", "api", 7)).thenReturn(files.toList())
    }

    /** A baseline of [files] taken when Implement was approved, at [at]: a look finds its count, a stop reads its files. */
    private fun baseline(
        vararg files: String,
        at: Instant = Instant.parse("2026-12-08T10:00:00Z"),
    ) {
        val stored =
            PrFileBaseline(task.id!!, "api", 7, files.joinToString("\n"), files.size, BaselineMoment.IMPLEMENT_APPROVED).withId().also {
                it.createdAt = at
            }
        val summary =
            object : PrFileBaselineSummary {
                override val id = stored.id!!
                override val fileCount = stored.fileCount
                override val takenWhen = stored.takenWhen
                override val createdAt = at
            }
        Mockito.`when`(baselines.findFirstByTaskIdAndRepoAndPrNumberOrderByCreatedAtDesc(task.id!!, "api", 7)).thenReturn(summary)
        Mockito.`when`(baselines.findById(stored.id!!)).thenReturn(Optional.of(stored))
    }

    private fun saved(): PrFileBaseline =
        Mockito
            .mockingDetails(baselines)
            .invocations
            .single { it.method.name == "save" }
            .arguments
            .single() as PrFileBaseline

    private fun raised(): Boolean = Mockito.mockingDetails(flags).invocations.any { it.method.name == "raise" }

    private fun filesRead(): Boolean = Mockito.mockingDetails(baselines).invocations.any { it.method.name == "findById" }

    @Test
    fun `the first look at a pull request takes the files it counts as the baseline and stops nothing`() {
        prHas("src/A.kt", "src/B.kt", "yarn.lock")

        guard.check(task, "acme", "api", 7, changedFiles = 3)

        assertThat(saved().fileList()).containsExactly("src/A.kt", "src/B.kt")
        assertThat(saved().takenWhen).isEqualTo(BaselineMoment.FIRST_LOOK)
        verifyNoInteractions(flags)
    }

    @Test
    fun `a pull request whose files could not have grown past the percent is not listed`() {
        baseline("src/A.kt", "src/B.kt")

        guard.check(task, "acme", "api", 7, changedFiles = 3)

        verify(gitHub, never()).listPrFiles("acme", "api", 7)
        assertThat(raised()).isFalse()
        assertThat(filesRead()).describedAs("the stored files are read for a stop alone").isFalse()
    }

    @Test
    fun `growth of more than the percent stops the task and names the new files`() {
        baseline("src/A.kt", "src/B.kt")
        prHas("src/A.kt", "src/B.kt", "src/C.kt", "src/HttpClient.kt", "go.sum")

        guard.check(task, "acme", "api", 7, changedFiles = 5)

        verify(flags).raise(
            task,
            NeedsHumanReason.PR_GROWTH,
            "api #7 changes 4 files, 2 when Implement was approved (+100%, more than the 50% allowed). New: src/C.kt, src/HttpClient.kt.",
            PrGrowthGuard.RAISED_BY,
            "api",
            7,
            false,
        )
    }

    @Test
    fun `growth of just the percent stops nothing, the files the project leaves out not counted`() {
        baseline("src/A.kt", "src/B.kt")
        prHas("src/A.kt", "src/B.kt", "src/C.kt", "yarn.lock")

        guard.check(task, "acme", "api", 7, changedFiles = 4)

        verify(gitHub).listPrFiles("acme", "api", 7)
        assertThat(raised()).isFalse()
        assertThat(filesRead()).isFalse()
    }

    @Test
    fun `a pull request whose count GitHub did not give is listed and compared`() {
        baseline("src/A.kt", "src/B.kt")
        prHas("src/A.kt", "src/B.kt", "src/C.kt", "src/D.kt")

        guard.check(task, "acme", "api", 7, changedFiles = null)

        assertThat(raised()).isTrue()
    }

    @Test
    fun `letting Cruise go on past the growth makes the files of that moment the baseline`() {
        prHas("src/A.kt", "src/B.kt", "src/C.kt", "src/D.kt", "Gemfile.lock")
        val flag = NeedsHumanFlag(task.id!!, NeedsHumanReason.PR_GROWTH, "grew", PrGrowthGuard.RAISED_BY, "api", 7)

        guard.onContinue(task, flag)

        assertThat(saved().fileCount).isEqualTo(4)
        assertThat(saved().takenWhen).isEqualTo(BaselineMoment.LET_GO_ON)
    }

    @Test
    fun `a pull request a person let go on, whose new baseline could not be taken then, is measured from its files now`() {
        baseline("src/A.kt", "src/B.kt", at = Instant.parse("2026-12-08T10:00:00Z"))
        Mockito
            .`when`(flags.lastContinued(task.id!!, NeedsHumanReason.PR_GROWTH, "api", 7))
            .thenReturn(Instant.parse("2026-12-08T11:00:00Z"))
        prHas("src/A.kt", "src/B.kt", "src/C.kt")

        guard.check(task, "acme", "api", 7, changedFiles = 3)

        assertThat(saved().fileCount).isEqualTo(3)
        assertThat(saved().takenWhen).isEqualTo(BaselineMoment.LET_GO_ON)
        assertThat(raised()).isFalse()
    }

    @Test
    fun `a baseline that counts no file is never compared`() {
        assertThat(PrGrowthGuard.growthPercent(0, 5)).isNull()
        assertThat(PrGrowthGuard.growthPercent(4, 9)).isEqualTo(125)
        assertThat(PrGrowthGuard.growthPercent(4, 3)).isEqualTo(-25)
    }
}
