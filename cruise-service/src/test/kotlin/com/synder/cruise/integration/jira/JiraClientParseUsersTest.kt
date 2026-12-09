package com.synder.cruise.integration.jira

import com.fasterxml.jackson.databind.ObjectMapper
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** The people of a user picker, as the QA field is read: each of a multi-user picker's, a single user picker's one. */
class JiraClientParseUsersTest {
    private val mapper = ObjectMapper()

    @Test
    fun `a multi-user picker gives each of its people, with the email and account id Jira shows`() {
        val users =
            JiraClient.parseUsers(
                mapper.readTree(
                    """[{"accountId":"acc-jane","displayName":"Jane QA","emailAddress":"jane@acme.example"},
                       {"accountId":"acc-max","displayName":"Max Tester"}]""",
                ),
            )

        assertThat(users.mapNotNull { it["displayName"]?.asText() }).containsExactly("Jane QA", "Max Tester")
        assertThat(users.mapNotNull { JiraClient.parseEmail(it) }).containsExactly("jane@acme.example")
        assertThat(users.mapNotNull { JiraClient.parseAccountId(it) }).containsExactly("acc-jane", "acc-max")
    }

    @Test
    fun `a single user picker gives its one person`() {
        val users =
            JiraClient.parseUsers(
                mapper.readTree("""{"accountId":"acc-jane","displayName":"Jane QA","emailAddress":" jane@acme.example "}"""),
            )

        assertThat(users.map { JiraClient.parseAccountId(it) }).containsExactly("acc-jane")
        assertThat(JiraClient.parseEmail(users.single())).isEqualTo("jane@acme.example")
    }

    @Test
    fun `an empty field gives nobody, and an email Jira hides gives none`() {
        assertThat(JiraClient.parseUsers(null)).isEmpty()
        assertThat(JiraClient.parseUsers(mapper.readTree("null"))).isEmpty()
        assertThat(JiraClient.parseUsers(mapper.readTree("[]"))).isEmpty()
        assertThat(JiraClient.parseEmail(mapper.readTree("""{"accountId":"acc-jane"}"""))).isNull()
        assertThat(JiraClient.parseEmail(mapper.readTree("""{"accountId":"acc-jane","emailAddress":null}"""))).isNull()
        assertThat(JiraClient.parseEmail(mapper.readTree("""{"accountId":"acc-jane","emailAddress":" "}"""))).isNull()
    }
}
