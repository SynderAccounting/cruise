package com.synder.cruise.delivery.service

import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.integration.circleci.CircleCiClient
import com.synder.cruise.integration.circleci.FailedTest
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class CiFailureDigestServiceTest {
    private val mapper = ObjectMapper()

    // ── parseFailedTests (CircleCiClient companion) ──────────────────────────────

    @Test
    fun `only failed and errored tests survive, with class, name and message`() {
        val node =
            mapper.readTree(
                """{"items":[
                  {"classname":"com.acme.FooTest","name":"handles refunds","result":"failure","message":"expected: 5 but was: 4"},
                  {"classname":"com.acme.FooTest","name":"green one","result":"success","message":null},
                  {"classname":null,"name":"boom","result":"error","message":"NullPointerException at Foo.kt:12"},
                  {"classname":"com.acme.BarTest","name":"skipped one","result":"skipped"}
                ]}""",
            )

        val failed = CircleCiClient.parseFailedTests(node)

        assertThat(failed).containsExactly(
            FailedTest("com.acme.FooTest", "handles refunds", "expected: 5 but was: 4"),
            FailedTest(null, "boom", "NullPointerException at Foo.kt:12"),
        )
    }

    @Test
    fun `a response without items yields nothing rather than throwing`() {
        assertThat(CircleCiClient.parseFailedTests(null)).isEmpty()
        assertThat(CircleCiClient.parseFailedTests(mapper.readTree("{}"))).isEmpty()
    }

    // ── format ───────────────────────────────────────────────────────────────────

    @Test
    fun `failed tests are listed under their workflow and job, message lines indented`() {
        val digest =
            CiFailureDigestService.format(
                pipelineNumber = 812,
                branch = "ACME-9-AI-x",
                failures =
                    listOf(
                        CiFailureDigestService.JobFailure(
                            workflow = "build-test",
                            job = "unit-tests",
                            failedTests =
                                listOf(
                                    FailedTest("com.acme.FooTest", "handles refunds", "expected: 5 but was: 4\n\nat Foo.kt:12"),
                                ),
                        ),
                    ),
            )

        assertThat(digest).contains("CI FAILURE DETAILS (CircleCI pipeline #812 on ACME-9-AI-x):")
        assertThat(digest).contains("workflow \"build-test\" / job \"unit-tests\": FAILED — 1 failed test(s):")
        assertThat(digest).contains("* com.acme.FooTest > handles refunds")
        assertThat(digest).contains("    expected: 5 but was: 4")
        assertThat(digest).contains("    at Foo.kt:12")
    }

    @Test
    fun `a job with no test results says the step itself failed instead of implying green tests`() {
        val digest =
            CiFailureDigestService.format(
                pipelineNumber = 1,
                branch = "b",
                failures = listOf(CiFailureDigestService.JobFailure(workflow = "build-test", job = "ktlint", failedTests = emptyList())),
            )

        assertThat(digest).contains("job \"ktlint\": FAILED — no test results reported")
        assertThat(digest).contains("Reproduce that check locally")
    }

    @Test
    fun `the test list is capped and says how many more failed`() {
        val many = (1..30).map { FailedTest("C", "t$it", null) }
        val digest =
            CiFailureDigestService.format(
                pipelineNumber = 1,
                branch = "b",
                failures = listOf(CiFailureDigestService.JobFailure("wf", "job", many)),
            )

        assertThat(digest).contains("* C > t25")
        assertThat(digest).doesNotContain("* C > t26")
        assertThat(digest).contains("… and 5 more failed test(s) in this job.")
    }
}
