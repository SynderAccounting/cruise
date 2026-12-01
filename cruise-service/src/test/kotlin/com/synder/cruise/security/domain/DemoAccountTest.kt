package com.synder.cruise.security.domain

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** What a demo account's request may not do: it reads everything it reaches and writes nothing it may only look at. */
class DemoAccountTest {
    @Test
    fun `a read goes through, wherever it is`() {
        for (path in listOf("/api/settings/view", "/api/prompts", "/api/org/members", "/api/admin/people", "/api/users/me/profile")) {
            assertThat(DemoAccount.refuses("GET", path)).describedAs(path).isFalse()
        }
        assertThat(DemoAccount.refuses("HEAD", "/api/settings/view")).isFalse()
        assertThat(DemoAccount.refuses("OPTIONS", "/api/settings/entries")).isFalse()
    }

    @Test
    fun `the settings, the prompts, the agents and the repository actions are not changed`() {
        assertThat(DemoAccount.refuses("PUT", "/api/settings/entries")).isTrue()
        assertThat(DemoAccount.refuses("put", "/api/settings/entries/delivery.base-branch")).describedAs("any case").isTrue()
        assertThat(DemoAccount.refuses("DELETE", "/api/settings/entries/delivery.base-branch")).isTrue()
        assertThat(DemoAccount.refuses("PUT", "/api/prompts/RESEARCH")).isTrue()
        assertThat(DemoAccount.refuses("DELETE", "/api/prompts/RESEARCH")).isTrue()
        assertThat(DemoAccount.refuses("POST", "/api/delivery/agents")).isTrue()
        assertThat(DemoAccount.refuses("POST", "/api/delivery/agents/7/regenerate")).isTrue()
        assertThat(DemoAccount.refuses("POST", "/api/delivery/repos/init")).isTrue()
        assertThat(DemoAccount.refuses("POST", "/api/delivery/running-tasks/apply")).isTrue()
    }

    @Test
    fun `a prompt is rendered for a task to read it`() {
        assertThat(DemoAccount.refuses("POST", "/api/prompts/RESEARCH/preview")).isFalse()
        assertThat(DemoAccount.refuses("POST", "/api/prompts/RESEARCH/preview/again")).isTrue()
    }

    @Test
    fun `nothing of its own and no organization changes`() {
        assertThat(DemoAccount.refuses("PUT", "/api/users/me/profile")).isTrue()
        assertThat(DemoAccount.refuses("PUT", "/api/users/me/tokens/projects")).isTrue()
        assertThat(DemoAccount.refuses("POST", "/api/users/me/tokens/test/github")).isTrue()
        assertThat(DemoAccount.refuses("POST", "/api/auth/sign-in-methods/github/link")).isTrue()
        assertThat(DemoAccount.refuses("DELETE", "/api/auth/sign-in-methods/github")).isTrue()
        assertThat(DemoAccount.refuses("DELETE", "/api/org/membership")).describedAs("leave").isTrue()
        assertThat(DemoAccount.refuses("POST", "/api/organizations")).describedAs("make one").isTrue()
        assertThat(DemoAccount.refuses("POST", "/api/invitations/accept")).describedAs("join one").isTrue()
        assertThat(DemoAccount.refuses("POST", "/api/invitations/decline")).isTrue()
        assertThat(DemoAccount.refuses("PATCH", "/api/project/people/7")).isTrue()
        assertThat(DemoAccount.refuses("PUT", "/api/admin/people/7/demo")).isTrue()
    }

    @Test
    fun `what its roles allow on tasks, and opening projects and signing in and out, go through`() {
        for (path in listOf("/api/delivery/tasks", "/api/delivery/7/advance", "/api/delivery/7/start-phase", "/api/chat/7/messages")) {
            assertThat(DemoAccount.refuses("POST", path)).describedAs(path).isFalse()
        }
        assertThat(DemoAccount.refuses("PUT", "/api/users/me/last-project")).isFalse()
        assertThat(DemoAccount.refuses("POST", "/api/auth/logout")).isFalse()
        assertThat(DemoAccount.refuses("POST", "/api/auth/refresh")).isFalse()
        assertThat(DemoAccount.refuses("POST", "/api/invitations/preview")).isFalse()
    }

    /** The path is matched as Spring MVC matches it, segment by segment and decoded: an encoded letter spells the same area. */
    @Test
    fun `an encoded spelling of a locked area is that area`() {
        assertThat(DemoAccount.refuses("DELETE", "/api/%6Frg/membership")).describedAs("leave").isTrue()
        assertThat(DemoAccount.refuses("PUT", "/api/users/me/%70rofile")).isTrue()
        assertThat(DemoAccount.refuses("PUT", "/api/%73ettings/entries")).isTrue()
        assertThat(DemoAccount.refuses("PUT", "/api/%61dmin/people/7/demo")).isTrue()
        assertThat(DemoAccount.refuses("DELETE", "/api/org;v=1/membership")).describedAs("a segment's parameters").isTrue()
        assertThat(DemoAccount.refuses("POST", "/api/prompts/RESEARCH/%70review")).describedAs("still the preview").isFalse()
    }

    @Test
    fun `an area is matched whole, never by the start of a longer name`() {
        assertThat(DemoAccount.refuses("POST", "/api/organizations")).isTrue()
        assertThat(DemoAccount.refuses("POST", "/api/org")).isTrue()
        assertThat(DemoAccount.refuses("POST", "/api/organizations-report")).isFalse()
        assertThat(DemoAccount.refuses("POST", "/api/settingsx")).isFalse()
        assertThat(DemoAccount.refuses("POST", "/api/projects/7")).isFalse()
    }
}
