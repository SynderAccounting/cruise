package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.integration.CheckedAddress
import com.synder.cruise.integration.OutboundAddressPolicy
import com.synder.cruise.integration.OutboundAddressRefused
import com.synder.cruise.shared.process.PortalGit
import com.synder.cruise.shared.process.PortalGitRefused
import java.io.File
import java.net.Inet6Address
import java.net.InetAddress
import java.time.Duration
import org.springframework.stereotype.Component

/**
 * Runs git commands. One that talks to GitHub is handed its token through a credential helper reading git's own
 * environment ([GitCredentials]) — never on its command line, where any process on the host could read it, and never on
 * disk (no token in the remote URL).
 *
 * Every command has a time limit ([timeout], `delivery.git-timeout-minutes`): one that outlives it is killed, with every
 * process it started, and answered as a failure saying so — and naming the repository, where it may have left a stale lock.
 * None runs a hook of the repository's ([PortalGit]): sessions write in these repositories.
 *
 * A command that talks to a remote is held to [addresses] unless its organization is exempt from the outbound checks
 * ([commandFor]): an exempt one's commands run as given. [settings] and [addresses] are null only in tests that
 * build one by hand: nothing is held there.
 */
@Component
class GitExecutor(
    private val settings: DeliverySettingsResolver? = null,
    private val addresses: OutboundAddressPolicy? = null,
) {
    /** Clones [url] into [targetDir] as [token]'s owner; [targetDir] must not already exist. */
    fun clone(
        url: String,
        targetDir: File,
        token: String?,
    ): GitResult {
        targetDir.parentFile?.mkdirs()
        return run(targetDir.parentFile ?: File("."), listOf("clone", url, targetDir.absolutePath), token)
    }

    internal fun scrub(text: String): String = text.replace(Regex("Authorization: Basic [A-Za-z0-9+/=]+"), "Authorization: Basic ***")

    /** How long one git command may run: `delivery.git-timeout-minutes`, 15 when unset or not above zero. */
    internal fun timeout(): Duration =
        Duration.ofMinutes(
            settings?.getLong(DeliverySettingKeys.GIT_TIMEOUT_MINUTES, DEFAULT_TIMEOUT_MINUTES)?.takeIf { it > 0 } ?: DEFAULT_TIMEOUT_MINUTES,
        )

    /** Runs `git <args>` in [workingDir]; never throws — inspect [GitResult.ok]. Output is token-scrubbed. */
    fun run(
        workingDir: File,
        args: List<String>,
    ): GitResult = run(workingDir, args, timeout())

    /**
     * [run] for a command that talks to GitHub as [token]'s owner: the token reaches git through [GitCredentials], not
     * through [args]. A null or blank [token] runs the command as [run] does.
     */
    fun run(
        workingDir: File,
        args: List<String>,
        token: String?,
    ): GitResult = run(workingDir, args, timeout(), GitCredentials.environment(token))

    /**
     * [run] with an explicit [timeout] ([runBounded]): a command that reaches it is killed together with its children (a
     * fetch's remote helper, a shell alias), and answered as a failure saying so, with exit code [TIMED_OUT_EXIT_CODE] — and
     * where it ran, and what a git stopped mid-command can leave behind there ([STALE_LOCK_HINT]). A [watch] stops it the
     * same way, the moment it gives a reason, which the answer carries. [credentials] is what [GitCredentials] hands a
     * command that talks to GitHub; [environment], what else its environment holds — a HOME of its own, say.
     */
    internal fun run(
        workingDir: File,
        args: List<String>,
        timeout: Duration,
        credentials: Map<String, String> = emptyMap(),
        watch: ProcessWatch? = null,
        environment: Map<String, String> = emptyMap(),
    ): GitResult {
        // What a session left in the repository's configuration to make git run a program goes first (PortalGit) — and a
        // repository that is not the directory's own is not touched at all.
        try {
            PortalGit.neutralize(workingDir)
        } catch (e: PortalGitRefused) {
            return GitResult(ok = false, exitCode = REFUSED_EXIT_CODE, output = scrub(e.message ?: "git was not run"))
        }
        val command =
            try {
                commandFor(workingDir, args)
            } catch (e: OutboundAddressRefused) {
                // Refused before git runs: nothing was cloned, fetched or pushed.
                return GitResult(ok = false, exitCode = REFUSED_EXIT_CODE, output = e.message)
            } catch (e: Exception) {
                // Where it goes could not be checked — the repository's remote unreadable, the policy failing: not run either.
                val why = e.message ?: e.javaClass.simpleName
                return GitResult(ok = false, exitCode = REFUSED_EXIT_CODE, output = scrub("git ${subcommandOf(args)} was not run: $UNCHECKED: $why"))
            }
        val run =
            runBounded(
                PortalGit.command(command),
                workingDir,
                timeout,
                environment = PortalGit.environment() + mapOf("GIT_TERMINAL_PROMPT" to "0") + environment + credentials,
                watch = watch,
            )
        val stopped =
            when {
                run.timedOut -> "git ${subcommandOf(args)} timed out after ${timeout.readable()} in ${workingDir.absolutePath} and was stopped"
                run.stoppedBy != null -> "git ${subcommandOf(args)} was stopped in ${workingDir.absolutePath}: ${run.stoppedBy}"
                else -> return GitResult(ok = run.exitCode == 0, exitCode = run.exitCode, output = scrub(run.output))
            }
        val said = run.output.trim()
        val message = stopped + (if (said.isEmpty()) "" else "\n$said") + "\n" + STALE_LOCK_HINT
        return GitResult(ok = false, exitCode = run.exitCode, output = scrub(message), timedOut = run.timedOut, stoppedBy = run.stoppedBy)
    }

    /**
     * [args] as git runs them for the work running now. Wherever [addresses] does not apply — an
     * exempt organization's work — exactly [args]. For another organization, a command that talks to a remote ([TALKS_TO_A_REMOTE]) goes only
     * where [OutboundAddressPolicy] lets it — a clone's URL, every URL of the remote the rest name — and runs https only,
     * following no redirect ([PROTOCOL_LIMITS]): no `file://`, no `ext::`, no hop to an inner host. A host name is pinned to
     * the addresses the check saw ([pinned]), so a DNS answering otherwise a moment later does not move git. Throws
     * [OutboundAddressRefused] for an address it refuses — one whose host does not resolve among them — and whatever else
     * stopped the check; [run] answers either as a command not run.
     */
    internal fun commandFor(
        workingDir: File,
        args: List<String>,
    ): List<String> {
        val policy = addresses?.takeIf { it.applies() } ?: return args
        val subcommand = subcommandOf(args)
        if (subcommand !in TALKS_TO_A_REMOTE) return args
        val checked = urlsOf(workingDir, args, subcommand).mapNotNull { policy.check(it) }
        return PROTOCOL_LIMITS + pinned(checked) + args
    }

    /**
     * `-c http.curloptResolve=HOST:PORT:ADDRESS[,ADDRESS]` (git 2.37 and later) for each name in [checked]: git's libcurl
     * connects to exactly the addresses the check saw for that host and port, instead of resolving the name again. An
     * address literal needs none: libcurl does not resolve it. It closes DNS rebinding, not a repository's own configuration
     * — an `http.<url>.curloptResolve` or a proxy set there wins — which only that organization's sessions write, and they
     * run commands on the box already.
     */
    private fun pinned(checked: List<CheckedAddress>): List<String> =
        checked
            .filter { it.named }
            .map { "http.curloptResolve=${it.host}:${it.port}:${it.addresses.joinToString(",") { address -> curlAddress(address) }}" }
            .distinct()
            .flatMap { listOf("-c", it) }

    /** [address] as `http.curloptResolve` takes it: an IPv6 address in brackets. */
    private fun curlAddress(address: InetAddress): String =
        address.hostAddress.substringBefore('%').let { if (address is Inet6Address) "[$it]" else it }

    /**
     * Every URL [args]' [subcommand] may go to: a clone's URL, or the URL given in a remote's place; otherwise every URL of
     * the remote they name — `origin` when they name none (`pull --rebase`) — as git itself reads them, `insteadOf` and
     * `pushInsteadOf` applied: each fetch URL and each push URL. A remote the repository does not have is an empty address,
     * which the policy refuses.
     */
    private fun urlsOf(
        workingDir: File,
        args: List<String>,
        subcommand: String,
    ): List<String> {
        val named = args.drop(args.indexOf(subcommand) + 1).firstOrNull { !it.startsWith("-") }
        if (subcommand == "clone") return listOf(named.orEmpty())
        val remote = named ?: "origin"
        if ("://" in remote) return listOf(remote)
        return (remoteUrls(workingDir, remote, push = false) + remoteUrls(workingDir, remote, push = true)).distinct()
    }

    /** `git remote get-url --all` of [remote] — its push URLs when [push] — or an empty address when git names none. */
    private fun remoteUrls(
        workingDir: File,
        remote: String,
        push: Boolean,
    ): List<String> {
        val run =
            runBounded(
                PortalGit.command(listOf("remote", "get-url") + (if (push) listOf("--push") else emptyList()) + listOf("--all", remote)),
                workingDir,
                timeout(),
                environment = PortalGit.environment(),
            )
        val urls =
            if (run.exitCode == 0) {
                run.output
                    .lines()
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
            } else {
                emptyList()
            }
        return urls.ifEmpty { listOf("") }
    }

    /** The git command [args] run — `fetch` for `-c core.quotePath=false fetch origin` — for a message that names it. */
    private fun subcommandOf(args: List<String>): String {
        var i = 0
        while (i < args.size) {
            val arg = args[i]
            when {
                arg == "-c" || arg == "-C" -> i += 2
                arg.startsWith("-") -> i++
                else -> return arg
            }
        }
        return "command"
    }

    companion object {
        const val DEFAULT_TIMEOUT_MINUTES = 15L

        /** The exit code of a command refused before git ran ([commandFor]): no git exits with it. */
        const val REFUSED_EXIT_CODE = -1

        /** Why a command was not run when [commandFor] failed for a reason other than a refusal. */
        private const val UNCHECKED = "Cruise could not check the address it would reach"

        /** The commands that talk to a remote. */
        private val TALKS_TO_A_REMOTE = setOf("clone", "fetch", "pull", "push", "ls-remote")

        /**
         * What another organization's git runs with: every transport refused but https — `file://`, `ext::`,
         * `git://`, ssh — and no redirect followed, so a server cannot send a clone to an inner host.
         */
        internal val PROTOCOL_LIMITS = listOf("-c", "protocol.allow=never", "-c", "protocol.https.allow=always", "-c", "http.followRedirects=false")

        /**
         * What a git killed mid-command can leave behind. Never removed automatically: a lock held by a git that is still
         * running is not stale, and telling the two apart is a person's call. Short, to fit the refresh's 500-character error.
         */
        private const val STALE_LOCK_HINT =
            "Stopping it may have left a lock in this repository (an index.lock or ref .lock under .git, or a locked worktree); " +
                "none is removed automatically — once no git process runs there, delete the stale .lock file or run git worktree unlock."
    }
}
