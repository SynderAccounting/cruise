package com.synder.cruise.skills.service

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** A skill repository's address is a public GitHub repository's, `https://github.com/{owner}/{repo}` with an optional `.git`, and nothing else. */
class GitHubSkillRepositoryTest {
    @Test
    fun `an https GitHub address names its owner and repository, with or without git at the end`() {
        val gstack = GitHubSkillRepository.parse("https://github.com/garrytan/gstack")

        assertThat(gstack).isEqualTo(GitHubSkillRepository("garrytan", "gstack"))
        assertThat(GitHubSkillRepository.parse("  https://github.com/obra/superpowers.git ")).isEqualTo(GitHubSkillRepository("obra", "superpowers"))
        assertThat(GitHubSkillRepository.parse("https://github.com/acme-org/skills.v2")?.repo).isEqualTo("skills.v2")
        assertThat(gstack?.address).isEqualTo("https://github.com/garrytan/gstack")
        assertThat(gstack?.cloneUrl).isEqualTo("https://github.com/garrytan/gstack.git")
    }

    @Test
    fun `anything else is no skill repository`() {
        val refused =
            listOf(
                "",
                "github.com/garrytan/gstack",
                "http://github.com/garrytan/gstack",
                "https://gitlab.com/garrytan/gstack",
                "https://github.com.evil.example/garrytan/gstack",
                "https://evil.example/github.com/garrytan/gstack",
                "https://user:token@github.com/garrytan/gstack",
                "https://github.com:443/garrytan/gstack",
                "https://github.com/garrytan",
                "https://github.com/garrytan/gstack/",
                "https://github.com/garrytan/gstack/tree/main",
                "https://github.com/garrytan/gstack?ref=main",
                "https://github.com/garrytan/gstack#readme",
                "https://github.com/garrytan/..",
                "https://github.com/garrytan/.",
                "https://github.com/-garrytan/gstack",
                "https://github.com/garry tan/gstack",
                "https://github.com/garrytan/gst%61ck",
                "file:///tmp/gstack",
                "ext::sh -c touch% /tmp/pwned",
                "https://github.com/garrytan/gstack\nhttps://evil.example/x",
            )
        for (address in refused) {
            assertThat(GitHubSkillRepository.parse(address)).describedAs(address).isNull()
        }
    }
}
