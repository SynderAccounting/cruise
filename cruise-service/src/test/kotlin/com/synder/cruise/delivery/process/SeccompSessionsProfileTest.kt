package com.synder.cruise.delivery.process

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import java.io.File
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * `docker/seccomp-sessions.json` — the seccomp profile the session sandbox needs (see its README): valid JSON with Docker's
 * default profile's structure, every one of the default's rules kept, and the one rule added, exactly — nothing broader.
 */
class SeccompSessionsProfileTest {
    private val file = File("../docker/seccomp-sessions.json")
    private val profile: JsonNode by lazy { ObjectMapper().readTree(file) }

    @Test
    fun `the profile is Docker's default profile - its structure, its default action, its architectures`() {
        assertThat(file).describedAs("run from cruise-service/: ${file.absolutePath}").isFile()
        assertThat(profile.fieldNames().asSequence().toList()).containsExactly("defaultAction", "defaultErrnoRet", "archMap", "syscalls")
        assertThat(profile.path("defaultAction").asText()).isEqualTo("SCMP_ACT_ERRNO")
        assertThat(profile.path("archMap").map { it.path("architecture").asText() }).contains("SCMP_ARCH_X86_64", "SCMP_ARCH_AARCH64")
        // The default's own rule for the same calls is still there, held to CAP_SYS_ADMIN: nothing of it was rewritten.
        assertThat(
            profile.path("syscalls").any { rule ->
                rule.path("includes").path("caps").any { it.asText() == "CAP_SYS_ADMIN" } &&
                    rule.path("names").any { it.asText() == "unshare" }
            },
        ).isTrue()
        assertThat(profile.path("syscalls").size()).isGreaterThan(50)
    }

    @Test
    fun `the one rule added is the sandbox's, last, and allows nothing else`() {
        val last = profile.path("syscalls").last()

        assertThat(last.path("names").map { it.asText() }).containsExactly("unshare", "clone", "clone3", "mount", "umount2", "pivot_root", "setns")
        assertThat(last.path("action").asText()).isEqualTo("SCMP_ACT_ALLOW")
        assertThat(last.fieldNames().asSequence().toList()).containsExactly("names", "action")
        val unconditional =
            profile.path("syscalls").filter { rule ->
                rule.path("action").asText() == "SCMP_ACT_ALLOW" && rule.path("names").any { it.asText() == "pivot_root" } && !rule.has("includes")
            }
        assertThat(unconditional).describedAs("only the added rule allows pivot_root outright").hasSize(1)
    }

    @Test
    fun `the README names the pinned commit the generator takes`() {
        val commit = Regex("COMMIT=\\$\\{1:-([0-9a-f]{40})}").find(File("../scripts/make-seccomp-sessions.sh").readText())?.groupValues?.get(1)

        assertThat(commit).isNotNull()
        assertThat(File("../docker/seccomp-sessions.README.md").readText()).contains(commit)
    }
}
