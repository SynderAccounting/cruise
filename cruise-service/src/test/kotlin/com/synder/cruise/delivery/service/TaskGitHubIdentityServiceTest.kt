package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.integration.CredentialResolver
import com.synder.cruise.integration.github.GitHubAccessProbe
import com.synder.cruise.integration.github.GitHubAccount
import com.synder.cruise.integration.github.GitHubClient
import com.synder.cruise.integration.github.RepoAccess
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.security.service.UserTokenService
import com.synder.cruise.tenancy.domain.Project
import com.synder.cruise.tenancy.repository.ProjectRepository
import com.synder.cruise.tenancy.service.ProjectReach
import java.util.Optional
import java.util.UUID
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.ArgumentMatchers
import org.mockito.Mock
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.quality.Strictness

private fun anyStr(): String = ArgumentMatchers.anyString() ?: ""

@Suppress("UNCHECKED_CAST")
private fun <T> anyListOf(): List<T> = (ArgumentMatchers.anyList<T>() ?: emptyList<T>())

/**
 * Who a task's GitHub work is attributed to. The whole point of the feature is that the answer is a person,
 * so the cases that must not silently fall back to the shared bot are the ones worth pinning.
 */
@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class TaskGitHubIdentityServiceTest {
    @Mock lateinit var userTokenService: UserTokenService

    @Mock lateinit var userRepository: UserRepository

    @Mock lateinit var gitHubClient: GitHubClient

    @Mock lateinit var accessProbe: GitHubAccessProbe

    @Mock lateinit var credentialResolver: CredentialResolver

    @Mock lateinit var projects: ProjectRepository

    private lateinit var taskGitHubIdentityService: TaskGitHubIdentityService

    /** People who are no longer members reaching the task's project: removed, or the project taken away. */
    private val outsiders = mutableSetOf<String>()
    private val asked = mutableListOf<Pair<String, UUID>>()

    /** People whose reach cannot be read: the database fails the statement. */
    private val unreadable = mutableSetOf<String>()

    @BeforeEach
    fun setUp() {
        val reach =
            ProjectReach { email, projectId ->
                asked += email to projectId
                check(email !in unreadable) { "the database is unreachable" }
                email !in outsiders
            }
        taskGitHubIdentityService =
            TaskGitHubIdentityService(userTokenService, userRepository, gitHubClient, accessProbe, credentialResolver, reach, projects)
    }

    /**
     * A person who left the organization, or lost the task's project, stops counting as its owner at once: the next
     * candidate who still reaches it takes over, and with none left the work runs under the portal's own account — a
     * removed person's personal token never pushes the organization's commits.
     */
    @Test
    fun `an owner who no longer reaches the task's project does not count, and the next one who does takes over`() {
        withToken("dev@acme.example", "ghp_dev")
        withToken("lead@acme.example", "ghp_lead")
        val project = UUID.randomUUID()
        val t = task(startedBy = "lead@acme.example", operator = "dev@acme.example").apply { projectId = project }

        outsiders += "dev@acme.example"
        assertEquals("lead@acme.example", taskGitHubIdentityService.ownerOf(t))
        assertEquals("ghp_lead", tokenUsedFor(t))
        assertTrue(asked.contains("dev@acme.example" to project))

        outsiders += "lead@acme.example"
        assertNull(taskGitHubIdentityService.ownerOf(t))
        assertNull(taskGitHubIdentityService.ownersOf(t).tokenOwner)
        assertNull(tokenUsedFor(t), "nobody's personal token: the portal's own account")
    }

    /** A list row asks who owns its task once, and a row whose owner can't be read shows none rather than failing the list. */
    @Test
    fun `a list row looks the owner up once, and one that can't be read is no owner`() {
        withToken("dev@acme.example", "ghp_dev")
        val t = task(startedBy = "lead@acme.example", operator = "dev@acme.example").apply { projectId = UUID.randomUUID() }

        assertEquals(GitHubOwners(owner = "dev@acme.example", tokenOwner = "dev@acme.example"), taskGitHubIdentityService.ownersOf(t))
        assertEquals(listOf("dev@acme.example"), asked.map { it.first }, "one statement for the first candidate who reaches it")

        unreadable += "dev@acme.example"
        assertEquals(GitHubOwners(owner = null, tokenOwner = null), taskGitHubIdentityService.ownersOf(t))
    }

    private fun withPortalAccount(
        login: String,
        id: Long,
    ) {
        `when`(credentialResolver.resolve("GITHUB_TOKEN")).thenReturn("ghp_portal")
        `when`(gitHubClient.userForToken("ghp_portal"))
            .thenReturn(GitHubAccount(login = login, id = id, name = null, email = null))
    }

    private fun task(
        startedBy: String?,
        operator: String? = null,
        assigneeEmail: String? = null,
    ): DeliveryTask =
        DeliveryTask(
            issueKey = "ACME-1",
            phase = DeliveryPhase.IMPLEMENT,
            startedBy = startedBy,
            operatorEmail = operator,
            assigneeEmail = assigneeEmail,
        )

    private fun withToken(
        email: String,
        token: String?,
    ) {
        `when`(userTokenService.hasGithubTokenFor(ArgumentMatchers.eq(email) ?: email, ArgumentMatchers.any())).thenReturn(token != null)
        `when`(userTokenService.githubTokenFor(ArgumentMatchers.eq(email) ?: email, ArgumentMatchers.any())).thenReturn(token)
    }

    private fun user(
        first: String,
        last: String,
        email: String,
    ) = User(email = email, firstName = first, lastName = last)

    /** What the resolver actually hands to GitHub, read the same way GitHubClient reads it. */
    private fun tokenUsedFor(task: DeliveryTask): String? =
        taskGitHubIdentityService.onBehalfOfOwner(task) { CredentialResolver.overrideOf("GITHUB_TOKEN") }

    @Test
    fun `the operator wins over whoever created the task`() {
        withToken("dev@acme.example", "ghp_dev")
        withToken("lead@acme.example", "ghp_lead")

        val t = task(startedBy = "lead@acme.example", operator = "dev@acme.example")

        assertEquals("dev@acme.example", taskGitHubIdentityService.ownerOf(t))
        assertEquals("ghp_dev", tokenUsedFor(t))
    }

    @Test
    fun `a task nobody has driven falls back to whoever created it by hand`() {
        withToken("lead@acme.example", "ghp_lead")

        val t = task(startedBy = "lead@acme.example")

        assertEquals("lead@acme.example", taskGitHubIdentityService.ownerOf(t))
        assertEquals("ghp_lead", tokenUsedFor(t))
    }

    @Test
    fun `jira-sync is not a person, so a synced task with no assignee runs as the bot`() {
        val t = task(startedBy = "jira-sync")

        assertNull(taskGitHubIdentityService.ownerOf(t))
        assertNull(taskGitHubIdentityService.ownersOf(t).tokenOwner)
        assertNull(tokenUsedFor(t), "no override — GitHubClient resolves the configured bot token")
    }

    @Test
    fun `a synced task nobody has driven runs as the Jira assignee`() {
        withToken("dev@acme.example", "ghp_dev")

        val t = task(startedBy = "jira-sync", assigneeEmail = "dev@acme.example")

        assertEquals("dev@acme.example", taskGitHubIdentityService.ownerOf(t), "the autopilot's work belongs to whoever the issue is assigned to")
        assertEquals("ghp_dev", tokenUsedFor(t))
    }

    @Test
    fun `whoever drove the task keeps it, even when Jira is assigned to someone else`() {
        withToken("dev@acme.example", "ghp_dev")
        withToken("lead@acme.example", "ghp_lead")

        val t = task(startedBy = "jira-sync", operator = "lead@acme.example", assigneeEmail = "dev@acme.example")

        assertEquals("lead@acme.example", taskGitHubIdentityService.ownerOf(t))
        assertEquals("ghp_lead", tokenUsedFor(t), "the assignee is only the default — a claim outranks it")
    }

    @Test
    fun `an operator without a saved token runs as the bot, and the card can say so`() {
        withToken("dev@acme.example", null)

        val t = task(startedBy = "jira-sync", operator = "dev@acme.example")

        assertEquals("dev@acme.example", taskGitHubIdentityService.ownerOf(t), "still the person responsible")
        assertNull(taskGitHubIdentityService.ownersOf(t).tokenOwner, "but not the identity the work runs under")
        assertNull(tokenUsedFor(t))
    }

    @Test
    fun `a blank token counts as none rather than as an empty Authorization header`() {
        `when`(userTokenService.hasGithubTokenFor(anyStr(), ArgumentMatchers.any())).thenReturn(true)
        `when`(userTokenService.githubTokenFor(ArgumentMatchers.eq("dev@acme.example") ?: "", ArgumentMatchers.any())).thenReturn("   ")

        assertNull(tokenUsedFor(task(startedBy = "dev@acme.example")))
    }

    // ── Commit authorship ────────────────────────────────────────────────────────

    /** What a commit would be authored as, read the same way the session env and `--author` read it. */
    private fun authorFor(task: DeliveryTask): GitAuthor? =
        taskGitHubIdentityService.onBehalfOfOwner(task) { TaskGitHubIdentityService.currentAuthor() }

    @Test
    fun `commits are authored with the account address GitHub can link back`() {
        withToken("dev@acme.example", "ghp_dev")
        `when`(gitHubClient.userForToken("ghp_dev"))
            .thenReturn(GitHubAccount(login = "devops-dev", id = 4242, name = "Dev Eloper", email = null))

        val author = authorFor(task(startedBy = "dev@acme.example"))

        assertEquals("Dev Eloper", author?.name)
        assertEquals(
            "4242+devops-dev@users.noreply.github.com",
            author?.email,
            "a private account email means the no-reply form, which GitHub still attributes",
        )
    }

    @Test
    fun `a public account email is used as it is`() {
        withToken("dev@acme.example", "ghp_dev")
        `when`(gitHubClient.userForToken("ghp_dev"))
            .thenReturn(GitHubAccount(login = "devops-dev", id = 1, name = null, email = "dev@users.example"))

        val author = authorFor(task(startedBy = "dev@acme.example"))

        assertEquals("devops-dev", author?.name, "no profile name — the login is what is left")
        assertEquals("dev@users.example", author?.email)
    }

    @Test
    fun `GitHub being unreachable still names the right person`() {
        withToken("dev@acme.example", "ghp_dev")
        `when`(gitHubClient.userForToken("ghp_dev")).thenThrow(RuntimeException("502"))
        `when`(userRepository.findByEmail("dev@acme.example")).thenReturn(user("Dev", "Eloper", "dev@acme.example"))

        val author = authorFor(task(startedBy = "dev@acme.example"))

        assertEquals("Dev Eloper", author?.name)
        assertEquals("dev@acme.example", author?.email, "not linkable on GitHub, but still not the bot")
    }

    /**
     * The stand-in for a lookup that failed used to be kept as the token's account: every later commit of that token carried
     * the owner's own address, which GitHub does not link to their profile, until the portal restarted.
     */
    @Test
    fun `a lookup that failed is asked again next time, and only an account GitHub answered is kept`() {
        withToken("dev@acme.example", "ghp_dev")
        `when`(gitHubClient.userForToken("ghp_dev"))
            .thenThrow(RuntimeException("502"))
            .thenReturn(GitHubAccount(login = "devops-dev", id = 4242, name = "Dev Eloper", email = null))
        `when`(userRepository.findByEmail("dev@acme.example")).thenReturn(user("Dev", "Eloper", "dev@acme.example"))
        val task = task(startedBy = "dev@acme.example")

        assertEquals("dev@acme.example", authorFor(task)?.email, "GitHub unreachable: the owner's own address, this once")
        assertEquals("4242+devops-dev@users.noreply.github.com", authorFor(task)?.email, "asked again, and answered")
        assertEquals("4242+devops-dev@users.noreply.github.com", authorFor(task)?.email)
        verify(gitHubClient, times(2)).userForToken("ghp_dev")
    }

    @Test
    fun `nobody owns the task — commits carry the portal account, not the container's git config`() {
        withPortalAccount("CruiseDeveloper", 7)

        val author = authorFor(task(startedBy = "jira-sync"))

        assertEquals("CruiseDeveloper", author?.name)
        assertEquals("7+CruiseDeveloper@users.noreply.github.com", author?.email)
    }

    @Test
    fun `even the portal token unreadable — no override, the container's git identity is the last resort`() {
        `when`(credentialResolver.resolve("GITHUB_TOKEN")).thenThrow(IllegalStateException("not configured"))

        assertNull(authorFor(task(startedBy = "jira-sync")))
    }

    @Test
    fun `the committer always matches the author — no 'X authored and Y committed' split on GitHub`() {
        withToken("dev@acme.example", "ghp_dev")
        `when`(gitHubClient.userForToken("ghp_dev"))
            .thenReturn(GitHubAccount(login = "devops-dev", id = 4242, name = "Dev Eloper", email = null))

        val committer =
            taskGitHubIdentityService.onBehalfOfOwner(task(startedBy = "dev@acme.example")) {
                CredentialResolver.overrideOf(TaskGitHubIdentityService.GIT_COMMITTER_NAME) to
                    CredentialResolver.overrideOf(TaskGitHubIdentityService.GIT_COMMITTER_EMAIL)
            }

        assertEquals("Dev Eloper", committer.first)
        assertEquals("4242+devops-dev@users.noreply.github.com", committer.second)
    }

    @Test
    fun `identity flags pin both author and committer, placed before the git subcommand`() {
        withToken("dev@acme.example", "ghp_dev")
        `when`(gitHubClient.userForToken("ghp_dev"))
            .thenReturn(GitHubAccount(login = "devops-dev", id = 4242, name = "Dev Eloper", email = null))

        val flags = taskGitHubIdentityService.onBehalfOfOwner(task(startedBy = "dev@acme.example")) { TaskGitHubIdentityService.gitIdentityFlags() }

        assertEquals(
            listOf("-c", "user.name=Dev Eloper", "-c", "user.email=4242+devops-dev@users.noreply.github.com"),
            flags.toList(),
        )
    }

    @Test
    fun `the override is dropped once the work is done`() {
        withToken("dev@acme.example", "ghp_dev")

        taskGitHubIdentityService.onBehalfOfOwner(task(startedBy = "dev@acme.example")) { }

        assertNull(CredentialResolver.overrideOf("GITHUB_TOKEN"), "a leaked override would attribute unrelated work to this user")
    }

    // ── Saying so out loud ───────────────────────────────────────────────────────
    // Falling back to the shared token is the one outcome nobody notices until a PR shows up under the wrong
    // name, so every phase start states which identity it got.

    @Test
    fun `the note names the person whose token the work will use`() {
        withToken("dev@acme.example", "ghp_dev")

        val note = taskGitHubIdentityService.identityNote(task(startedBy = "dev@acme.example"))

        assertFalse(note.fallbackToBot)
        assertTrue(note.text.contains("dev@acme.example"), note.text)
    }

    /**
     * The owner's work runs under the token they saved for the task's
     * project — a token is one project's — and under the portal's in a project they saved none for, the note
     * naming the project where a token would be saved.
     */
    @Test
    fun `the owner's work runs under the token saved for the task's project, else under the portal's`() {
        val a1 = UUID.randomUUID()
        val a3 = UUID.randomUUID()
        val dev = ArgumentMatchers.eq("dev@acme.example") ?: ""
        `when`(userTokenService.githubTokenFor(dev, ArgumentMatchers.eq(a1) ?: a1)).thenReturn("ghp_project")
        `when`(projects.findById(a3)).thenReturn(Optional.of(Project(orgId = UUID.randomUUID(), key = "ops", name = "Ops", storageKey = "acme-ops")))

        assertEquals("ghp_project", tokenUsedFor(task(startedBy = "jira-sync", operator = "dev@acme.example").apply { projectId = a1 }))
        val none = task(startedBy = "jira-sync", operator = "dev@acme.example").apply { projectId = a3 }
        assertNull(tokenUsedFor(none))
        val note = taskGitHubIdentityService.identityNote(none)
        assertTrue(note.fallbackToBot)
        assertTrue(note.text.contains("no GitHub token saved for Ops (My profile → GitHub tokens)"), note.text)
        assertFalse(note.text.contains("for their account"), note.text)
    }

    @Test
    fun `the note warns when the owner saved no token, and names them`() {
        withToken("dev@acme.example", null)

        val note = taskGitHubIdentityService.identityNote(task(startedBy = "jira-sync", operator = "dev@acme.example"))

        assertTrue(note.fallbackToBot)
        assertTrue(note.text.contains("dev@acme.example"), note.text)
        assertTrue(note.text.contains("My profile → GitHub"), "the warning has to say where to fix it: ${note.text}")
    }

    @Test
    fun `the note warns when the task has no owner at all`() {
        val note = taskGitHubIdentityService.identityNote(task(startedBy = "jira-sync"))

        assertTrue(note.fallbackToBot)
        assertTrue(note.text.contains("no owner"), note.text)
    }

    // --- Reads run as the portal, writes as the owner ---

    @Test
    fun `a read inside the owner's wrap uses the portal token, not theirs`() {
        withToken("dev@acme.example", "ghp_dev")
        val t = task(startedBy = "dev@acme.example")

        val duringRead =
            taskGitHubIdentityService.onBehalfOfOwner(
                t,
            ) { TaskGitHubIdentityService.asPortal { CredentialResolver.overrideOf("GITHUB_TOKEN") } }

        assertNull(duringRead, "no override left in force — GitHubClient resolves the configured portal token")
    }

    @Test
    fun `the owner's token is back in force for the write that follows the read`() {
        withToken("dev@acme.example", "ghp_dev")
        val t = task(startedBy = "dev@acme.example")

        val afterRead =
            taskGitHubIdentityService.onBehalfOfOwner(t) {
                TaskGitHubIdentityService.asPortal { CredentialResolver.overrideOf("GITHUB_TOKEN") }
                CredentialResolver.overrideOf("GITHUB_TOKEN")
            }

        assertEquals("ghp_dev", afterRead, "a read must not disarm the wrap for everything after it")
    }

    @Test
    fun `a portal read keeps the commit author and names whose token it stepped out of`() {
        withToken("dev@acme.example", "ghp_dev")
        `when`(userRepository.findByEmail("dev@acme.example")).thenReturn(user("Dev", "Eloper", "dev@acme.example"))
        val t = task(startedBy = "dev@acme.example")

        val seen =
            taskGitHubIdentityService.onBehalfOfOwner(t) {
                TaskGitHubIdentityService.asPortal { TaskGitHubIdentityService.currentAuthor() to TaskGitHubIdentityService.currentTokenOwner() }
            }

        assertEquals("dev@acme.example", seen.first?.email, "only the GitHub token steps aside; the author is untouched")
        assertEquals("dev@acme.example", seen.second, "a failure has to be able to name the owner even mid-read")
    }

    @Test
    fun `outside any wrap a portal read changes nothing`() {
        val t = task(startedBy = "jira-sync")

        assertNull(
            taskGitHubIdentityService.onBehalfOfOwner(t) { TaskGitHubIdentityService.asPortal { CredentialResolver.overrideOf("GITHUB_TOKEN") } },
        )
        assertNull(TaskGitHubIdentityService.asPortal { CredentialResolver.overrideOf("GITHUB_TOKEN") })
    }

    // --- The access probe behind the hand-over warning ---

    @Test
    fun `a hand-over target whose token cannot see the task's repos is reported`() {
        withToken("dev@acme.example", "ghp_dev")
        val t = task(startedBy = "dev@acme.example")
        t.repoTargets.add(DeliveryRepoTarget(taskId = UUID.randomUUID(), repo = "backend", branch = "b"))
        `when`(accessProbe.unreadable(anyStr(), anyListOf())).thenReturn(listOf(RepoAccess("backend", 404)))
        `when`(accessProbe.describe(anyStr(), anyListOf())).thenReturn("cannot read acme-org/backend (404)")

        assertEquals("cannot read acme-org/backend (404)", taskGitHubIdentityService.accessProblemOf(t))
    }

    @Test
    fun `an owner with no token saved is not an access problem`() {
        withToken("dev@acme.example", null)
        val t = task(startedBy = "dev@acme.example")
        t.repoTargets.add(DeliveryRepoTarget(taskId = UUID.randomUUID(), repo = "backend", branch = "b"))

        assertNull(taskGitHubIdentityService.accessProblemOf(t), "no token means the documented shared-token fallback, not a broken token")
        verify(accessProbe, never()).unreadable(anyStr(), anyListOf())
    }

    @Test
    fun `a token that can see every repository reports nothing`() {
        withToken("dev@acme.example", "ghp_dev")
        val t = task(startedBy = "dev@acme.example")
        t.repoTargets.add(DeliveryRepoTarget(taskId = UUID.randomUUID(), repo = "backend", branch = "b"))
        `when`(accessProbe.unreadable(anyStr(), anyListOf())).thenReturn(emptyList())

        assertNull(taskGitHubIdentityService.accessProblemOf(t))
    }
}
