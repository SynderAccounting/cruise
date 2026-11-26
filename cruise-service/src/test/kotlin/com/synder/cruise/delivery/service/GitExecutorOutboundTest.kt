package com.synder.cruise.delivery.service

import com.synder.cruise.integration.OutboundAddressPolicy
import com.synder.cruise.shared.process.PortalGit
import com.synder.cruise.tenancy.SeedTenancy
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantContext
import com.synder.cruise.tenancy.TenantSource
import com.synder.cruise.tenancy.TestTenancy
import com.synder.cruise.tenancy.domain.Organization
import com.synder.cruise.tenancy.domain.OrganizationStatus
import com.synder.cruise.tenancy.repository.OrganizationRepository
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.time.Duration
import java.util.Optional
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatCode
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

/**
 * Clones of other organizations are https: for an organization other than the seed one, a git command that
 * talks to a remote goes only where the outbound address policy lets it, https only and following no redirect; for
 * the seed organization the command line is exactly as it always was.
 */
class GitExecutorOutboundTest {
    @TempDir lateinit var tmp: File

    private val acmeId = UUID.randomUUID()
    private val acme = Tenant(acmeId, UUID.randomUUID(), "acme")
    private val organizations =
        mock(OrganizationRepository::class.java).also {
            `when`(it.findById(acmeId)).thenReturn(Optional.of(Organization(slug = "acme", name = "Acme Ltd", status = OrganizationStatus.ACTIVE)))
            // The seed organization's flag, as a migration sets it.
            `when`(it.findById(SeedTenancy.ORG_ID)).thenReturn(
                Optional.of(Organization(slug = "acme", name = "Acme", status = OrganizationStatus.ACTIVE, outboundExempt = true)),
            )
        }

    /**
     * The policy as the portal has it — the thread's tenant — with [resolve] for its resolver: by default git.acme.example
     * is public, an address literal is itself, and any other host does not resolve (the resolver throws, as the real one
     * does).
     */
    private fun policy(resolve: (String) -> List<InetAddress> = ::resolved) =
        OutboundAddressPolicy(TenantSource { TenantContext.get() }, organizations, resolve, emptyList())

    private fun resolved(host: String): List<InetAddress> =
        listOf(
            if (host == "git.acme.example") {
                InetAddress.getByName("93.184.216.34")
            } else {
                runCatching { InetAddress.ofLiteral(host) }.getOrElse { throw UnknownHostException(host) }
            },
        )

    private val git = GitExecutor(addresses = policy())

    @Test
    fun `the seed organization's command lines are exactly as they always were, its ssh and file addresses included`() {
        val commands =
            listOf(
                listOf("clone", "git@github.com:acme-org/core.git", "/opt/repos/core"),
                listOf("clone", "https://github.com/acme-org/core.git", "/opt/repos/core"),
                listOf("-c", "core.quotePath=false", "fetch", "origin"),
                listOf("push", "origin", "ACME-1-AI"),
                listOf("pull", "--rebase"),
            )

        for (args in commands) {
            assertThat(TenantContext.run(TestTenancy.SEED) { git.commandFor(tmp, args) }).describedAs("exempt: $args").isEqualTo(args)
        }
        assertThat(TenantContext.run(TestTenancy.SEED) { git.commandFor(tmp, commands[1]) }.none { it.startsWith("http.curloptResolve") })
            .isTrue()
    }

    @Test
    fun `another organization's clone of a public https address runs https only, following no redirect, pinned to what was checked`() {
        val args = listOf("clone", "https://git.acme.example/acme/core.git", "/opt/repos/.projects/acme-web/core")

        val command = TenantContext.run(acme) { git.commandFor(tmp, args) }

        assertThat(command).isEqualTo(
            listOf("-c", "protocol.allow=never", "-c", "protocol.https.allow=always", "-c", "http.followRedirects=false") +
                listOf("-c", "http.curloptResolve=git.acme.example:443:93.184.216.34") + args,
        )
        assertThat(TenantContext.run(acme) { git.commandFor(tmp, listOf("status")) }).describedAs("a local command").containsExactly("status")
    }

    /**
     * The pin names the port the URL does, every address the name resolved to — an IPv6 one in brackets — and is left out
     * for an address literal, which git does not resolve.
     */
    @Test
    fun `the pin names the URL's port and every address checked, and an address literal has none`() {
        val many = mapOf("git.acme.example" to listOf("93.184.216.34", "2606:4700:4700::1111"))
        val pinning = GitExecutor(addresses = policy { host -> many[host]?.map { InetAddress.getByName(it) } ?: resolved(host) })

        val named = TenantContext.run(acme) { pinning.commandFor(tmp, listOf("clone", "https://git.acme.example:8443/acme/core.git", "core")) }
        val literal = TenantContext.run(acme) { pinning.commandFor(tmp, listOf("clone", "https://93.184.216.34/acme/core.git", "core")) }

        assertThat(named).containsSubsequence("-c", "http.curloptResolve=git.acme.example:8443:93.184.216.34,[2606:4700:4700:0:0:0:0:1111]", "clone")
        assertThat(literal).isEqualTo(GitExecutor.PROTOCOL_LIMITS + listOf("clone", "https://93.184.216.34/acme/core.git", "core"))
    }

    /** The pin is git's own: with it, git connects to the pinned address for a name no DNS knows. */
    @Test
    fun `git with the pin connects to the pinned address and resolves nothing`() {
        val accepted = AtomicInteger()
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            server.soTimeout = 15_000
            val listener =
                Thread {
                    try {
                        server.accept().use { accepted.incrementAndGet() }
                    } catch (_: SocketTimeoutException) {
                        // Nothing came: the assertion below says so.
                    }
                }.apply { start() }
            val port = server.localPort

            val result =
                GitExecutor().run(
                    tmp,
                    listOf("-c", "http.curloptResolve=git.acme.example:$port:127.0.0.1", "ls-remote", "https://git.acme.example:$port/acme/core.git"),
                    Duration.ofSeconds(30),
                )
            listener.join(20_000)

            assertThat(result.ok).isFalse()
            assertThat(accepted.get()).describedAs(result.output).isEqualTo(1)
        }
    }

    @Test
    fun `another organization's clone of an inner address is refused before git runs`() {
        val target = File(tmp, "clones/core")

        val result = TenantContext.run(acme) { git.clone("https://10.0.0.5/acme/core.git", target, token = null) }

        assertThat(result.ok).isFalse()
        assertThat(result.exitCode).isEqualTo(GitExecutor.REFUSED_EXIT_CODE)
        assertThat(result.output).isEqualTo("Cruise only reaches public https addresses for Acme Ltd: 10.0.0.5 is not a public address")
        assertThat(target).doesNotExist()
    }

    @Test
    fun `another organization's ssh or local clone address is no https address, and is refused`() {
        val ssh = TenantContext.run(acme) { git.clone("git@github.com:acme/core.git", File(tmp, "a"), token = null) }
        val local = TenantContext.run(acme) { git.clone("file://${repository().absolutePath}", File(tmp, "b"), token = null) }

        assertThat(ssh.output).isEqualTo("Cruise only reaches public https addresses for Acme Ltd: github.com:acme/core.git is not https")
        assertThat(local.output).isEqualTo("Cruise only reaches public https addresses for Acme Ltd: file:// is not https")
        assertThat(File(tmp, "b")).doesNotExist()
    }

    /** A fetch goes where the clone's own remote points: a clone the seed organization made from a local path fetches as before. */
    @Test
    fun `a fetch is held to the address of the remote it names`() {
        val clone = File(tmp, "clone")
        assertThat(TenantContext.run(TestTenancy.SEED) { git.clone("file://${repository().absolutePath}", clone, token = null) }.ok).isTrue()

        val asSeed = TenantContext.run(TestTenancy.SEED) { git.run(clone, listOf("fetch", "origin"), null) }
        val asAcme = TenantContext.run(acme) { git.run(clone, listOf("fetch", "origin"), null) }
        val unknownRemote = TenantContext.run(acme) { git.run(clone, listOf("fetch", "upstream"), null) }

        assertThat(asSeed.ok).describedAs(asSeed.output).isTrue()
        assertThat(asAcme.ok).isFalse()
        assertThat(asAcme.output).isEqualTo("Cruise only reaches public https addresses for Acme Ltd: file:// is not https")
        assertThat(unknownRemote.output).isEqualTo("Cruise only reaches public https addresses for Acme Ltd: an empty address is not https")
    }

    /** `run` never throws: a host that does not resolve, or a check that fails, is a command not run — never a crash. */
    @Test
    fun `another organization's clone of a host that does not resolve is refused, nothing thrown`() {
        val unresolved = TenantContext.run(acme) { git.clone("https://gone.acme.example/acme/core.git", File(tmp, "d"), token = null) }
        val failing = GitExecutor(addresses = policy { throw IllegalStateException("the resolver is down") })

        assertThat(unresolved.ok).isFalse()
        assertThat(unresolved.exitCode).isEqualTo(GitExecutor.REFUSED_EXIT_CODE)
        assertThat(unresolved.output).isEqualTo("Cruise only reaches public https addresses for Acme Ltd: gone.acme.example does not resolve")
        assertThatCode {
            val result = TenantContext.run(acme) { failing.clone("https://git.acme.example/acme/core.git", File(tmp, "e"), token = null) }
            assertThat(result.ok).isFalse()
            assertThat(result.exitCode).isEqualTo(GitExecutor.REFUSED_EXIT_CODE)
            assertThat(result.output).isEqualTo("git clone was not run: Cruise could not check the address it would reach: the resolver is down")
        }.doesNotThrowAnyException()
        assertThat(File(tmp, "d")).doesNotExist()
    }

    /** Git's libcurl reads `0177.0.0.1` as 127.0.0.1 and `012.0.0.2` as 10.0.0.2: neither is cloned from. */
    @Test
    fun `another organization's clone of an IPv4 address written in octal or hex is refused`() {
        listOf("0177.0.0.1", "012.0.0.2", "0x7f.0.0.1", "2130706433", "127.1", "0x7f000001").forEach { host ->
            val result = TenantContext.run(acme) { git.clone("https://$host/acme/core.git", File(tmp, "f"), token = null) }

            assertThat(result.exitCode).describedAs(host).isEqualTo(GitExecutor.REFUSED_EXIT_CODE)
            assertThat(result.output).describedAs(host).startsWith("Cruise only reaches public https addresses for Acme Ltd: ")
        }
    }

    /**
     * Git goes where its configuration sends it, not only where `remote.<name>.url` says: an `insteadOf` rewriting the URL,
     * a push URL, a second URL. A rewriting rule is removed before git runs ([PortalGit.neutralize]); every URL git reports
     * for the remote is held to the policy.
     */
    @Test
    fun `every URL git would use for the remote is held to the policy, insteadOf and push URLs included`() {
        val clone = File(tmp, "remotes").apply { mkdirs() }
        val plain = GitExecutor()
        check(plain.run(clone, listOf("init", "-q")).ok)
        check(plain.run(clone, listOf("remote", "add", "origin", "https://git.acme.example/acme/core.git")).ok)
        val fetch = listOf("fetch", "origin")

        assertThat(TenantContext.run(acme) { git.commandFor(clone, fetch) })
            .containsSubsequence("-c", "http.curloptResolve=git.acme.example:443:93.184.216.34", "fetch")

        check(plain.run(clone, listOf("config", "url.https://10.0.0.5/.insteadOf", "https://git.acme.example/")).ok)
        PortalGit.neutralize(clone)
        assertThat(TenantContext.run(acme) { git.commandFor(clone, fetch) })
            .describedAs("the rule is gone: git goes where the remote says")
            .containsSubsequence("-c", "http.curloptResolve=git.acme.example:443:93.184.216.34", "fetch")
        assertThat(plain.run(clone, listOf("config", "--get-regexp", "^url\\.")).output).isEmpty()

        check(plain.run(clone, listOf("config", "remote.origin.pushurl", "https://10.0.0.6/acme/core.git")).ok)
        assertThat(TenantContext.run(acme) { git.run(clone, listOf("push", "origin", "main")) }.output)
            .isEqualTo("Cruise only reaches public https addresses for Acme Ltd: 10.0.0.6 is not a public address")
        assertThat(TenantContext.run(acme) { git.run(clone, fetch) }.output).describedAs("a fetch, the push URL too").contains("10.0.0.6")
        check(plain.run(clone, listOf("config", "--unset", "remote.origin.pushurl")).ok)

        check(plain.run(clone, listOf("config", "--add", "remote.origin.url", "https://10.0.0.7/acme/core.git")).ok)
        assertThat(TenantContext.run(acme) { git.run(clone, listOf("pull", "--rebase")) }.output)
            .isEqualTo("Cruise only reaches public https addresses for Acme Ltd: 10.0.0.7 is not a public address")
    }

    @Test
    fun `a person in no organization runs no git that talks to a remote`() {
        val result = TenantContext.runAsNobody { git.clone("https://git.acme.example/acme/core.git", File(tmp, "c"), token = null) }

        assertThat(result.output).isEqualTo(OutboundAddressPolicy.NOBODY)
    }

    /** The limits are git's own: with them, git itself refuses every transport but https. */
    @Test
    fun `git with the limits refuses a transport other than https by itself`() {
        val result = GitExecutor().run(tmp, GitExecutor.PROTOCOL_LIMITS + listOf("clone", "file://${repository().absolutePath}", "limited"))

        assertThat(result.ok).isFalse()
        assertThat(result.output).contains("transport 'file' not allowed")
        assertThat(File(tmp, "limited")).doesNotExist()
    }

    /** A repository with one commit, to clone from. */
    private fun repository(): File {
        val source = File(tmp, "source").apply { mkdirs() }
        if (File(source, ".git").exists()) return source
        val plain = GitExecutor()
        check(plain.run(source, listOf("init", "-q")).ok)
        check(plain.run(source, listOf("-c", "user.email=t@t", "-c", "user.name=t", "commit", "--allow-empty", "-q", "-m", "init")).ok)
        return source
    }
}
