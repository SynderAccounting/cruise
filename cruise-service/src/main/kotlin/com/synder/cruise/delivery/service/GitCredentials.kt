package com.synder.cruise.delivery.service

import com.synder.cruise.integration.github.GitCredentialHosts

/**
 * How a git process gets a GitHub token without it on a command line: a credential helper that reads the token from
 * the process's own environment. Shared by the portal's git commands ([GitExecutor]) and an agent session's process
 * ([AgentSessionManager]).
 *
 * A command line is readable by every process on the host (`/proc/<pid>/cmdline`, `ps`), so a concurrent agent session
 * could read a token passed as `http.extraHeader`; an environment is readable only by the same user and root. Agent
 * sessions still run as the portal's user, so this narrows the exposure rather than closing it.
 *
 * The helper is set through `GIT_CONFIG_*` rather than `-c` for the same reason, and `$GITHUB_TOKEN` stays
 * un-interpolated so the token appears in no config value or log line. The empty value FIRST resets any helper
 * inherited from ~/.gitconfig: credential.helper is multi-valued and tried in turn, so a stored credential would keep
 * winning and the owner's token would never reach the push that carries their name. The `if` (not `&&`) keeps the exit
 * status zero for `store`/`erase`, which it answers with nothing: a per-process credential must not be written to disk.
 *
 * The helper answers only the hosts `GITHUB_TOKEN_HOSTS` lists ([GitCredentialHosts]), so a remote a repository's
 * configuration points at another server gets no token. With the variable unset it answers any host.
 */
internal object GitCredentials {
    const val HELPER =
        "!f() { test \"\$1\" = get || return 0; h=; while IFS= read -r l; do case \"\$l\" in host=*) h=\${l#host=};; esac; done; " +
            "h=\$(printf %s \"\$h\" | tr A-Z a-z); " +
            "if test -n \"\${GITHUB_TOKEN_HOSTS+x}\"; then case \" \$GITHUB_TOKEN_HOSTS \" in *\" \$h \"*) ;; *) return 0;; esac; fi; " +
            "echo username=x-access-token; echo password=\$GITHUB_TOKEN; }; f"

    /** The environment that hands [token] to git, or nothing for no token. Nothing may prompt: a refused credential must fail loudly. */
    fun environment(
        token: String?,
        hosts: String? = GitCredentialHosts.current(),
    ): Map<String, String> {
        if (token.isNullOrBlank()) return emptyMap()
        return listOfNotNull(hosts?.let { "GITHUB_TOKEN_HOSTS" to it }).toMap() +
            mapOf(
                "GITHUB_TOKEN" to token,
                "GIT_CONFIG_COUNT" to "2",
                "GIT_CONFIG_KEY_0" to "credential.helper",
                "GIT_CONFIG_VALUE_0" to "",
                "GIT_CONFIG_KEY_1" to "credential.helper",
                "GIT_CONFIG_VALUE_1" to HELPER,
                "GIT_ASKPASS" to "/bin/echo",
                "GIT_TERMINAL_PROMPT" to "0",
            )
    }
}
