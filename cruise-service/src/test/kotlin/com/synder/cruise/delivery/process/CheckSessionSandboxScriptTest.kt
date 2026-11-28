package com.synder.cruise.delivery.process

import com.synder.cruise.delivery.service.oomSacrificialCommand
import java.io.File
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * `scripts/check-session-sandbox.sh` checks a server's sandbox by building it the way the portal does, in shell: it has to
 * keep doing so. A change to the builder or the self-check that the script does not follow fails here.
 */
class CheckSessionSandboxScriptTest {
    private val script = File("scripts/check-session-sandbox.sh").readText()

    @Test
    fun `the script makes the namespaces the portal makes, in its order`() {
        assertThat(script).contains(SessionSandbox.ISOLATION.joinToString(" "))
    }

    @Test
    fun `the script finds the system's directories and leaves out what the self-check leaves out`() {
        assertThat(script).contains("for d in ${SandboxSelfCheck.SYSTEM_DIRECTORIES.joinToString(" ")}; do")
        assertThat(script).contains("for never in ${SandboxSelfCheck.NEVER_SHOWN.joinToString(" ")}; do")
    }

    @Test
    fun `the script mounts what the portal mounts, in its order, and wraps bwrap as the portal does`() {
        assertThat(script).contains("--dev /dev --proc /proc --bind \"\$tmp\" /tmp \$project \$last --chdir \"\$workdir\" -- \"\$@\"")
        assertThat(script).contains("--bind \$FB \$FB --tmpfs \$FB/${SessionSandbox.PROJECTS_DIR}")
        assertThat(script).contains("'${oomSacrificialCommand(emptyList())[2]}' agent-session")
        assertThat(script).contains("for name in skills agents commands; do", "for name in settings.json CLAUDE.md; do")
    }

    @Test
    fun `the script forbids nested user namespaces as the portal does, where bwrap takes it`() {
        assertThat(script).contains("NESTED=\"${SessionSandbox.NO_NESTED_USERNS.joinToString(" ")}\"")
    }

    /** The base is the portal's setting: given, or the compose file's variable — never guessed from HOME. */
    @Test
    fun `the script takes the repositories' base from the portal's setting, never from HOME`() {
        assertThat(script).contains("BASE=\${1:-\${DELIVERY_REPOS_BASE_PATH:-}}")
        assertThat(script).doesNotContain("\${HOME:-/opt/repos}")
    }
}
