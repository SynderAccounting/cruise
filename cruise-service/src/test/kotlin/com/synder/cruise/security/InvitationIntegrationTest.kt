package com.synder.cruise.security

import org.junit.jupiter.api.Tag
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.context.ActiveProfiles

/** [InvitationScenarios]. The context is UsersPageIntegrationTest's — a real port — so no new one starts. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Tag("integration")
class InvitationIntegrationTest : InvitationScenarios()
