package com.synder.cruise.skills.service

import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.skills.domain.SkillCollection
import com.synder.cruise.skills.dto.ClaudeReadinessResponse
import com.synder.cruise.skills.dto.SkillLibraryResponse
import com.synder.cruise.skills.repository.SkillCollectionRepository
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.springframework.transaction.PlatformTransactionManager

/**
 * A check for updates reads repositories on its request's own thread, for as long as a request may take: an organization
 * has one at a time, so asking again and again starts no reads beside the one under way.
 */
class SkillCheckServiceTest {
    private val acme = UUID.randomUUID()
    private val globex = UUID.randomUUID()

    /** Acme's check stays in its first read until [finish] is counted down; [reading] says it is there. */
    private val reading = CountDownLatch(1)
    private val finish = CountDownLatch(1)

    private val collections =
        mock(SkillCollectionRepository::class.java).also { rows ->
            `when`(rows.findByOrgIdOrderByInstalledAtAsc(acme)).thenAnswer {
                reading.countDown()
                check(finish.await(WAIT_SECONDS, TimeUnit.SECONDS)) { "the check was never let on" }
                emptyList<SkillCollection>()
            }
            `when`(rows.findByOrgIdOrderByInstalledAtAsc(globex)).thenReturn(emptyList())
        }
    private val library =
        mock(SkillLibraryService::class.java).also { service ->
            for (orgId in listOf(acme, globex)) `when`(service.list(orgId)).thenReturn(EMPTY)
        }
    private val repositories = mock(RepositoryGit::class.java)
    private val service =
        SkillCheckService(
            collections,
            SkillDirectories(mock(DeliverySettingsResolver::class.java)),
            repositories,
            PluginFetcher(repositories),
            library,
            mock(PlatformTransactionManager::class.java),
        )

    @Test
    fun `an organization has one check at a time, another organization's runs beside it, and the next runs once it is done`() {
        val worker = Executors.newSingleThreadExecutor()
        try {
            val first = worker.submit<SkillLibraryResponse> { service.check(acme) }
            assertThat(reading.await(WAIT_SECONDS, TimeUnit.SECONDS)).describedAs("the first check is reading").isTrue()

            assertThatThrownBy { service.check(acme) }
                .isInstanceOfSatisfying(SkillRefusal::class.java) { assertThat(it.code).isEqualTo(SkillRefusal.BUSY) }
            assertThat(service.check(globex)).describedAs("another organization's check is not held up").isEqualTo(EMPTY)

            finish.countDown()
            assertThat(first.get(WAIT_SECONDS, TimeUnit.SECONDS)).isEqualTo(EMPTY)
            assertThat(service.check(acme)).describedAs("once it is done, the next one runs").isEqualTo(EMPTY)
        } finally {
            finish.countDown()
            worker.shutdownNow()
        }
    }

    private companion object {
        const val WAIT_SECONDS = 10L

        val EMPTY =
            SkillLibraryResponse(
                collections = emptyList(),
                usedBytes = 0,
                roomBytes = CollectionLimits.ORGANIZATION_ROOM,
                claude = ClaudeReadinessResponse(ready = true, problem = null),
                sandboxOn = true,
            )
    }
}
