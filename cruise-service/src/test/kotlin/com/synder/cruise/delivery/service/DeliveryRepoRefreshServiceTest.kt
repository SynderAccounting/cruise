package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.domain.DeliveryRepo
import com.synder.cruise.delivery.domain.RepoRefreshStatus
import com.synder.cruise.delivery.repository.DeliveryRepoRepository
import com.synder.cruise.integration.CredentialResolver
import com.synder.cruise.security.service.UserTokenService
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantContext
import java.io.File
import java.util.Collections
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.io.TempDir
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers
import org.mockito.Mock
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.quality.Strictness

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class DeliveryRepoRefreshServiceTest {
    @Mock lateinit var settings: DeliverySettingsResolver

    @Mock lateinit var credentialResolver: CredentialResolver

    @Mock lateinit var userTokenService: UserTokenService

    @Mock lateinit var gitExecutor: GitExecutor

    @Mock lateinit var repoRepository: DeliveryRepoRepository

    @Mock lateinit var policy: LocalSessionPolicy

    @TempDir lateinit var reposDir: File

    private lateinit var deliveryRepoRefreshService: DeliveryRepoRefreshService

    // Typed matcher helpers (bare any() NPEs on non-null Kotlin params in this project).
    private fun <T> anyOfType(clazz: Class<T>): T = ArgumentMatchers.any(clazz)

    private fun anyString(): String = ArgumentMatchers.any(String::class.java) ?: ""

    private fun <T> anyList(): List<T> = ArgumentMatchers.anyList()

    // eq() returns null, which NPEs on a non-null Kotlin param; substitute the value so the (already
    // registered) matcher survives.
    private fun <T> eqValue(value: T): T = ArgumentMatchers.eq(value) ?: value

    private fun present(repo: String) {
        File(reposDir, "$repo/.git").mkdirs()
    }

    private fun missingGit(repo: String) {
        File(reposDir, repo).mkdirs() // dir exists but no .git → NOT present
    }

    @BeforeEach
    fun setUp() {
        deliveryRepoRefreshService =
            DeliveryRepoRefreshService(settings, credentialResolver, userTokenService, gitExecutor, repoRepository, NodeModulesProvisioner(), policy)
        `when`(settings.getString(DeliverySettingKeys.REPOS_BASE_PATH, "/opt/repos")).thenReturn(reposDir.absolutePath)
        `when`(repoRepository.save(anyOfType(DeliveryRepo::class.java))).thenAnswer { it.getArgument(0) }
        `when`(repoRepository.findByName(anyString())).thenReturn(null)
    }

    /** The fetch — the one command that talks to GitHub, and so the one run with a token. */
    private fun fetchAnswers(result: GitResult) {
        `when`(gitExecutor.run(anyOfType(File::class.java), anyList<String>(), ArgumentMatchers.any<String>())).thenReturn(result)
    }

    @Test
    fun `fetches only present repos and records success`() {
        present("backend")
        missingGit("other")
        `when`(settings.getList(DeliverySettingKeys.TARGET_REPOS, emptyList()))
            .thenReturn(listOf("backend", "other", "ghost"))
        fetchAnswers(GitResult(ok = true, exitCode = 0, output = "Already up to date."))

        deliveryRepoRefreshService.refreshAll("me@x.com", null)

        // Only "backend" is PRESENT (has .git); "other" has no .git; "ghost" has no dir.
        verify(gitExecutor, times(1)).run(anyOfType(File::class.java), anyList<String>(), ArgumentMatchers.any<String>())
        val saved = ArgumentCaptor.forClass(DeliveryRepo::class.java)
        verify(repoRepository, times(1)).save(saved.capture())
        assertEquals("backend", saved.value.name)
        assertEquals(RepoRefreshStatus.SUCCESS, saved.value.lastFetchStatus)
        assertNull(saved.value.lastFetchError)
        assertNotNull(saved.value.lastFetchedAt)
        assertEquals("me@x.com", saved.value.lastRefreshedBy)
    }

    @Test
    fun `records failure with error when fetch fails`() {
        present("backend")
        `when`(settings.getList(DeliverySettingKeys.TARGET_REPOS, emptyList())).thenReturn(listOf("backend"))
        fetchAnswers(GitResult(ok = false, exitCode = 128, output = "fatal: could not read from remote"))

        deliveryRepoRefreshService.refreshAll("scheduler", null)

        val saved = ArgumentCaptor.forClass(DeliveryRepo::class.java)
        verify(repoRepository).save(saved.capture())
        assertEquals(RepoRefreshStatus.FAILED, saved.value.lastFetchStatus)
        assertTrue(saved.value.lastFetchError!!.contains("could not read from remote"))
    }

    @Test
    fun `fast-forwards the main clone to origin base after a successful fetch`() {
        present("backend")
        `when`(settings.getList(DeliverySettingKeys.TARGET_REPOS, emptyList())).thenReturn(listOf("backend"))
        `when`(settings.getString(DeliverySettingKeys.BASE_BRANCH, "")).thenReturn("production")
        fetchAnswers(GitResult(ok = true, exitCode = 0, output = "Already up to date."))
        // Blanket ok; abbrev-ref HEAD returns "production" so no checkout is needed before the reset.
        `when`(gitExecutor.run(anyOfType(File::class.java), anyList()))
            .thenReturn(GitResult(ok = true, exitCode = 0, output = "production"))

        deliveryRepoRefreshService.refreshAll("me@x.com", null)

        verify(gitExecutor).run(anyOfType(File::class.java), eqValue(listOf("reset", "--hard", "origin/production")))
    }

    @Test
    fun `fetches but fast-forwards nothing while the project names no base branch`() {
        present("backend")
        `when`(settings.getList(DeliverySettingKeys.TARGET_REPOS, emptyList())).thenReturn(listOf("backend"))
        `when`(settings.getString(DeliverySettingKeys.BASE_BRANCH, "")).thenReturn("")
        fetchAnswers(GitResult(ok = true, exitCode = 0, output = "Already up to date."))

        deliveryRepoRefreshService.refreshAll("me@x.com", null)

        // Only the fetch runs: there is no branch to check out or reset the main clone to.
        verify(gitExecutor, times(1)).run(anyOfType(File::class.java), anyList<String>(), ArgumentMatchers.any<String>())
        verify(gitExecutor, never()).run(anyOfType(File::class.java), anyList())
    }

    /** A phase start preparing a worktree of the clone holds it; the refresh's fetch and hard reset wait their turn. */
    @Test
    fun `the refresh of a repository waits while a preparation holds its clone`() {
        present("backend")
        `when`(settings.getList(DeliverySettingKeys.TARGET_REPOS, emptyList())).thenReturn(listOf("backend"))
        fetchAnswers(GitResult(ok = true, exitCode = 0, output = "Already up to date."))
        val holds = CountDownLatch(1)
        val release = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(2)
        try {
            pool.submit {
                RepoLocks.withLock(File(reposDir, "backend")) {
                    holds.countDown()
                    release.await(10, TimeUnit.SECONDS)
                }
            }
            assertTrue(holds.await(5, TimeUnit.SECONDS))
            val refresh = pool.submit { deliveryRepoRefreshService.refreshAll("scheduler", null) }

            assertThrows(TimeoutException::class.java) { refresh.get(300, TimeUnit.MILLISECONDS) }
            verify(gitExecutor, never()).run(anyOfType(File::class.java), anyList<String>(), ArgumentMatchers.any<String>())
            release.countDown()
            refresh.get(10, TimeUnit.SECONDS)
            verify(gitExecutor).run(anyOfType(File::class.java), anyList<String>(), ArgumentMatchers.any<String>())
        } finally {
            pool.shutdownNow()
        }
    }

    /**
     * The npm install after a fast-forward is minutes when the lockfile changed, and it used to run under the clone's lock:
     * every phase start of that repository waited for the whole install before it could prepare its worktree.
     */
    @Test
    fun `the npm install after a refresh does not hold the clone`() {
        present("backend")
        `when`(settings.getList(DeliverySettingKeys.TARGET_REPOS, emptyList())).thenReturn(listOf("backend"))
        `when`(settings.getBoolean(DeliverySettingKeys.NPM_PROVISION_ENABLED, true)).thenReturn(true)
        fetchAnswers(GitResult(ok = true, exitCode = 0, output = "Already up to date."))
        val installing = CountDownLatch(1)
        val installed = CountDownLatch(1)
        val npm =
            object : NodeModulesProvisioner() {
                override fun ensureInstalled(repoRoot: File): List<String> {
                    installing.countDown()
                    installed.await(10, TimeUnit.SECONDS)
                    return emptyList()
                }
            }
        val service = DeliveryRepoRefreshService(settings, credentialResolver, userTokenService, gitExecutor, repoRepository, npm, policy)
        val pool = Executors.newFixedThreadPool(2)
        try {
            val refresh = pool.submit { service.refreshAll("scheduler", null) }
            assertTrue(installing.await(5, TimeUnit.SECONDS))

            val start = pool.submit<String> { RepoLocks.withLock(File(reposDir, "backend")) { "prepared" } }

            assertEquals("prepared", start.get(2, TimeUnit.SECONDS), "a phase start gets the clone while npm installs")
            verify(repoRepository).save(anyOfType(DeliveryRepo::class.java)) // the fetch is on record before the install
            installed.countDown()
            refresh.get(10, TimeUnit.SECONDS)
        } finally {
            pool.shutdownNow()
        }
    }

    /** One refresh at a time per project: another project's is not refused while one runs, and each runs as its project. */
    @Test
    fun `a refresh runs as its project, one at a time per project`() {
        val acme = Tenant(UUID.randomUUID(), UUID.randomUUID(), "acme")
        val beta = Tenant(UUID.randomUUID(), UUID.randomUUID(), "beta")
        val roots = mapOf(acme to File(reposDir, "acme"), beta to File(reposDir, "beta"))
        `when`(settings.getString(DeliverySettingKeys.REPOS_BASE_PATH, "/opt/repos")).thenAnswer { roots.getValue(TenantContext.get()!!).path }
        val release = CountDownLatch(1)
        val ran = Collections.synchronizedList(mutableListOf<Tenant?>())
        `when`(settings.getList(DeliverySettingKeys.TARGET_REPOS, emptyList())).thenAnswer {
            ran += TenantContext.get()
            release.await(5, TimeUnit.SECONDS)
            emptyList<String>()
        }

        TenantContext.run(acme) { deliveryRepoRefreshService.startRefresh("u@e.com") }
        assertThrows(IllegalStateException::class.java) { TenantContext.run(acme) { deliveryRepoRefreshService.startRefresh("u@e.com") } }
        TenantContext.run(beta) { deliveryRepoRefreshService.startRefresh("u@e.com") }
        assertTrue(TenantContext.run(beta) { deliveryRepoRefreshService.isRefreshing() })
        release.countDown()
        val deadline = System.currentTimeMillis() + 5000
        while (roots.keys.any { TenantContext.run(it) { deliveryRepoRefreshService.isRefreshing() } } && System.currentTimeMillis() < deadline) {
            Thread.sleep(20)
        }

        assertEquals(listOf(false, false), roots.keys.map { TenantContext.run(it) { deliveryRepoRefreshService.isRefreshing() } })
        assertEquals(listOf(acme, beta), ran.toList())
    }

    /** A refresh a person starts fetches under the token they saved for the project it runs in. */
    @Test
    fun `a refresh fetches under the caller's token for the project it runs in`() {
        val acme = Tenant(UUID.randomUUID(), UUID.randomUUID(), "acme")
        present("backend")
        `when`(settings.getList(DeliverySettingKeys.TARGET_REPOS, emptyList())).thenReturn(listOf("backend"))
        `when`(userTokenService.githubTokenFor("u@e.com", acme.projectId)).thenReturn("PROJECT_TOKEN")
        fetchAnswers(GitResult(ok = true, exitCode = 0, output = "Already up to date."))

        TenantContext.run(acme) { deliveryRepoRefreshService.startRefresh("u@e.com") }
        val deadline = System.currentTimeMillis() + 5000
        while (TenantContext.run(acme) { deliveryRepoRefreshService.isRefreshing() } && System.currentTimeMillis() < deadline) {
            Thread.sleep(20)
        }

        verify(gitExecutor).run(anyOfType(File::class.java), anyList<String>(), eqValue("PROJECT_TOKEN"))
    }

    /** A failed token lookup must not leave the project "already in progress" until a restart. */
    @Test
    fun `a token lookup that throws leaves nothing marked running, and a second attempt is admitted`() {
        `when`(settings.getList(DeliverySettingKeys.TARGET_REPOS, emptyList())).thenReturn(emptyList())
        `when`(userTokenService.githubTokenFor("u@e.com", null))
            .thenThrow(RuntimeException("token lookup failed"))
            .thenReturn(null)
        `when`(credentialResolver.resolveOrNull("GITHUB_TOKEN")).thenReturn(null)

        assertThrows(RuntimeException::class.java) { deliveryRepoRefreshService.startRefresh("u@e.com") }
        assertFalse(deliveryRepoRefreshService.isRefreshing(), "a failed token lookup must not leave the project marked as refreshing")

        // Admitted, not refused with "already in progress" — the earlier failure left nothing running.
        deliveryRepoRefreshService.startRefresh("u@e.com")
        val deadline = System.currentTimeMillis() + 5000
        while (deliveryRepoRefreshService.isRefreshing() && System.currentTimeMillis() < deadline) {
            Thread.sleep(20)
        }
        assertFalse(deliveryRepoRefreshService.isRefreshing(), "the second attempt did not finish in time")
    }
}
