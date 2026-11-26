package com.synder.cruise.delivery.service

import com.synder.cruise.configuration.WebSocketEventPublisher
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.dto.AgentsFileInfo
import com.synder.cruise.delivery.dto.RepoAgentsFileResponse
import com.synder.cruise.delivery.dto.RepoState
import com.synder.cruise.delivery.repository.DeliveryRepoRepository
import com.synder.cruise.integration.CredentialResolver
import com.synder.cruise.security.service.UserTokenService
import com.synder.cruise.sources.canonicalSourceSettings
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantContext
import java.io.File
import java.util.Collections
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.io.TempDir
import org.mockito.ArgumentMatchers
import org.mockito.Mock
import org.mockito.Mockito
import org.mockito.Mockito.`when`
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.quality.Strictness

@Suppress("UNCHECKED_CAST")
private fun <T> anyOf(clazz: Class<T>): T = ArgumentMatchers.any(clazz) as T

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class DeliveryRepoInitServiceTest {
    @Mock lateinit var settings: DeliverySettingsResolver

    @Mock lateinit var credentialResolver: CredentialResolver

    @Mock lateinit var userTokenService: UserTokenService

    @Mock lateinit var gitExecutor: GitExecutor

    @Mock lateinit var wsPublisher: WebSocketEventPublisher

    @Mock lateinit var agentsFileService: AgentsFileService

    @Mock lateinit var repoRepository: DeliveryRepoRepository

    @TempDir lateinit var tmp: File
    private lateinit var deliveryRepoInitService: DeliveryRepoInitService

    @BeforeEach
    fun setUp() {
        `when`(settings.getString(DeliverySettingKeys.REPOS_BASE_PATH, "/opt/repos")).thenReturn(tmp.absolutePath)
        deliveryRepoInitService =
            DeliveryRepoInitService(
                settings,
                credentialResolver,
                userTokenService,
                gitExecutor,
                wsPublisher,
                agentsFileService,
                repoRepository,
                NodeModulesProvisioner(),
                canonicalSourceSettings(),
                org.mockito.Mockito.mock(com.synder.cruise.delivery.service.LocalSessionPolicy::class.java),
            )
        `when`(agentsFileService.info(ArgumentMatchers.anyString()))
            .thenReturn(AgentsFileInfo(present = false, generating = false))
        `when`(gitExecutor.run(anyOf(File::class.java), ArgumentMatchers.anyList()))
            .thenReturn(GitResult(true, 0, "CLAUDE.md"))
    }

    @Test
    fun `status reports present, missing and not_a_git_repo`() {
        File(tmp, "present/.git").mkdirs()
        File(tmp, "plain").mkdirs()
        `when`(settings.getList(ArgumentMatchers.anyString(), ArgumentMatchers.anyList()))
            .thenReturn(listOf("present", "plain", "missing"))

        val s = deliveryRepoInitService.status()

        assertFalse(s.inProgress)
        assertEquals(tmp.absolutePath, s.basePath)
        assertEquals(RepoState.PRESENT, s.repos.first { it.repo == "present" }.state)
        assertEquals(RepoState.NOT_A_GIT_REPO, s.repos.first { it.repo == "plain" }.state)
        assertEquals(RepoState.MISSING, s.repos.first { it.repo == "missing" }.state)
    }

    @Test
    fun `resolveToken prefers the caller's token for the project over the settings GITHUB_TOKEN`() {
        val web = Tenant(UUID.randomUUID(), UUID.randomUUID(), "acme-web")
        `when`(userTokenService.githubTokenFor("u@e.com", web.projectId)).thenReturn("USER_TOKEN")
        `when`(credentialResolver.resolveOrNull("GITHUB_TOKEN")).thenReturn("SETTINGS_TOKEN")

        assertEquals("USER_TOKEN", TenantContext.run(web) { deliveryRepoInitService.resolveToken("u@e.com") })
    }

    /** The caller's token for the project the request runs in — the one they saved for it. */
    @Test
    fun `resolveToken asks for the caller's token in the project the request runs in`() {
        val web = Tenant(UUID.randomUUID(), UUID.randomUUID(), "acme-web")
        `when`(userTokenService.githubTokenFor("u@e.com", web.projectId)).thenReturn("PROJECT_TOKEN")

        assertEquals("PROJECT_TOKEN", TenantContext.run(web) { deliveryRepoInitService.resolveToken("u@e.com") })
    }

    @Test
    fun `resolveToken falls back to the settings GITHUB_TOKEN`() {
        `when`(userTokenService.githubTokenFor("u@e.com", null)).thenReturn(null)
        `when`(credentialResolver.resolveOrNull("GITHUB_TOKEN")).thenReturn("SETTINGS_TOKEN")
        assertEquals("SETTINGS_TOKEN", deliveryRepoInitService.resolveToken("u@e.com"))
    }

    @Test
    fun `startInit clones missing repos with the resolved token then publishes finished`() {
        `when`(settings.getList(ArgumentMatchers.anyString(), ArgumentMatchers.anyList()))
            .thenReturn(listOf("repoA"))
        `when`(settings.getString(DeliverySettingKeys.GITHUB_ORG, "")).thenReturn("MyOrg")
        // Capture URL via thenAnswer (avoids Kotlin null-check intrinsic on kotlin.String in verify context).
        var capturedUrl: String? = null
        `when`(gitExecutor.clone(ArgumentMatchers.anyString(), anyOf(File::class.java), ArgumentMatchers.isNull()))
            .thenAnswer { inv ->
                capturedUrl = inv.getArgument(0)
                GitResult(true, 0, "")
            }

        deliveryRepoInitService.startInit("u@e.com")
        waitUntilIdle()

        assertEquals("https://github.com/MyOrg/repoA.git", capturedUrl)
        Mockito.verify(gitExecutor).clone(ArgumentMatchers.anyString(), anyOf(File::class.java), ArgumentMatchers.isNull())
        Mockito.verify(wsPublisher, Mockito.atLeastOnce()).publishRepoInitProgress(anyOf(Any::class.java))
    }

    @Test
    fun `a failed clone with no token to clone with says so before git's own words`() {
        val gitSaid = "fatal: could not read Username for 'https://github.com': terminal prompts disabled"

        assertEquals("${DeliveryRepoInitService.NO_GITHUB_TOKEN} $gitSaid", deliveryRepoInitService.cloneFailure("$gitSaid\n", token = null))
        assertEquals(gitSaid, deliveryRepoInitService.cloneFailure("$gitSaid\n", token = "ghp_x"))
        assertEquals(DeliveryRepoInitService.NO_GITHUB_TOKEN, deliveryRepoInitService.cloneFailure("", token = null))
        assertEquals(DeliveryRepoInitService.GIT_OUTPUT_TAIL, deliveryRepoInitService.cloneFailure("x".repeat(2000), token = "ghp_x").length)
    }

    @Test
    fun `startInit rejects a concurrent run`() {
        `when`(settings.getList(ArgumentMatchers.anyString(), ArgumentMatchers.anyList()))
            .thenReturn(listOf("repoA"))
        `when`(settings.getString(DeliverySettingKeys.GITHUB_ORG, "")).thenReturn("MyOrg")
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        `when`(gitExecutor.clone(ArgumentMatchers.anyString(), anyOf(File::class.java), ArgumentMatchers.isNull()))
            .thenAnswer {
                started.countDown()
                release.await()
                GitResult(true, 0, "")
            }

        deliveryRepoInitService.startInit("u@e.com")
        assertTrue(started.await(2, TimeUnit.SECONDS))
        assertThrows(IllegalStateException::class.java) { deliveryRepoInitService.startInit("u@e.com") }
        release.countDown()
        waitUntilIdle()
    }

    @Test
    fun `status attaches the agents file only for present repos, as its service describes it`() {
        File(tmp, "present/.git").mkdirs()
        `when`(settings.getList(ArgumentMatchers.anyString(), ArgumentMatchers.anyList()))
            .thenReturn(listOf("present", "missing"))
        val guide =
            AgentsFileInfo(present = true, generating = false, source = "committed", fileName = "AGENTS.md", updatedAt = "2026-11-18T10:00:00Z")
        `when`(agentsFileService.info("present")).thenReturn(guide)

        val s = deliveryRepoInitService.status()

        assertEquals(guide, s.repos.first { it.repo == "present" }.agentsFile)
        assertNull(s.repos.first { it.repo == "missing" }.agentsFile)
    }

    @Test
    fun `isTargetRepo reflects the configured target list`() {
        `when`(settings.getList(ArgumentMatchers.anyString(), ArgumentMatchers.anyList()))
            .thenReturn(listOf("a", "b"))
        assertTrue(deliveryRepoInitService.isTargetRepo("a"))
        assertFalse(deliveryRepoInitService.isTargetRepo("zzz"))
    }

    @Test
    fun `the agents file's content and its generation are its service's`() {
        val content = RepoAgentsFileResponse("repoA", "AGENTS.md", "generated", "# Hello")
        `when`(agentsFileService.content("repoA")).thenReturn(content)
        `when`(agentsFileService.start("repoA")).thenReturn("Gemini")

        assertEquals(content, deliveryRepoInitService.agentsFileContentOrNull("repoA"))
        assertNull(deliveryRepoInitService.agentsFileContentOrNull("repoB"))
        assertEquals("Gemini", deliveryRepoInitService.startAgentsFile("repoA"))
    }

    /** One initialization at a time per project: another project's is not refused while one runs, and each runs as its project. */
    @Test
    fun `an initialization runs as its project, one at a time per project`() {
        val acme = Tenant(UUID.randomUUID(), UUID.randomUUID(), "acme")
        val beta = Tenant(UUID.randomUUID(), UUID.randomUUID(), "beta")
        val roots = mapOf(acme to File(tmp, "acme"), beta to File(tmp, "beta"))
        `when`(settings.getString(DeliverySettingKeys.REPOS_BASE_PATH, "/opt/repos")).thenAnswer { roots.getValue(TenantContext.get()!!).path }
        `when`(settings.getString(DeliverySettingKeys.GITHUB_ORG, "")).thenReturn("MyOrg")
        val release = CountDownLatch(1)
        val finished = Collections.synchronizedList(mutableListOf<Tenant?>())
        Mockito
            .doAnswer {
                finished += TenantContext.get()
                release.await(5, TimeUnit.SECONDS)
                null
            }.`when`(wsPublisher)
            .publishRepoInitProgress(anyOf(Any::class.java))

        TenantContext.run(acme) { deliveryRepoInitService.startInit("u@e.com") }
        assertThrows(IllegalStateException::class.java) { TenantContext.run(acme) { deliveryRepoInitService.startInit("u@e.com") } }
        TenantContext.run(beta) { deliveryRepoInitService.startInit("u@e.com") }
        assertTrue(TenantContext.run(beta) { deliveryRepoInitService.status().inProgress })
        release.countDown()
        roots.keys.forEach { tenant -> TenantContext.run(tenant) { waitUntilIdle() } }

        assertEquals(listOf(acme, beta), finished.toList())
    }

    /** A failed token lookup must not leave the project "already in progress" until a restart. */
    @Test
    fun `a token lookup that throws leaves nothing marked running, and a second attempt is admitted`() {
        `when`(settings.getList(ArgumentMatchers.anyString(), ArgumentMatchers.anyList())).thenReturn(emptyList())
        `when`(settings.getString(DeliverySettingKeys.GITHUB_ORG, "")).thenReturn("MyOrg")
        `when`(userTokenService.githubTokenFor("u@e.com", null))
            .thenThrow(RuntimeException("token lookup failed"))
            .thenReturn(null)
        `when`(credentialResolver.resolveOrNull("GITHUB_TOKEN")).thenReturn(null)

        assertThrows(RuntimeException::class.java) { deliveryRepoInitService.startInit("u@e.com") }
        assertFalse(deliveryRepoInitService.status().inProgress, "a failed token lookup must not leave the project marked as in progress")

        // Admitted, not refused with "already in progress" — the earlier failure left nothing running.
        deliveryRepoInitService.startInit("u@e.com")
        waitUntilIdle()
    }

    private fun waitUntilIdle() {
        val deadline = System.currentTimeMillis() + 5000
        while (deliveryRepoInitService.status().inProgress && System.currentTimeMillis() < deadline) {
            Thread.sleep(20)
        }
        assertFalse(deliveryRepoInitService.status().inProgress, "init did not finish in time")
    }
}
