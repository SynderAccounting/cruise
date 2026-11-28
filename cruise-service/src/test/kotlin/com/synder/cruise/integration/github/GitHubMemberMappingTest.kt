package com.synder.cruise.integration.github

import com.fasterxml.jackson.databind.ObjectMapper
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * `/orgs/{org}/members` reports GitHub's "simple user": login, id, avatar_url — and no real name. The
 * reviewer picker shows exactly that, so the mapping has to survive the fields GitHub leaves out instead of
 * turning them into empty strings the UI would render as a broken avatar.
 */
class GitHubMemberMappingTest {
    private val json = ObjectMapper()

    @Test
    fun `a member row maps to login, id and avatar`() {
        val node =
            json.readTree(
                """{"login":"alice","id":42,"avatar_url":"https://avatars.githubusercontent.com/u/42?v=4"}""",
            )

        val member = GitHubClient.toMember(node)

        assertThat(member.login).isEqualTo("alice")
        assertThat(member.id).isEqualTo(42L)
        assertThat(member.avatarUrl).isEqualTo("https://avatars.githubusercontent.com/u/42?v=4")
    }

    @Test
    fun `a row without an avatar has null, not an empty string`() {
        val node = json.readTree("""{"login":"bob","id":7}""")

        assertThat(GitHubClient.toMember(node).avatarUrl).isNull()
    }

    @Test
    fun `a row without an id still maps — the login is what the setting stores`() {
        val node = json.readTree("""{"login":"carol"}""")

        val member = GitHubClient.toMember(node)

        assertThat(member.login).isEqualTo("carol")
        assertThat(member.id).isNull()
    }
}
