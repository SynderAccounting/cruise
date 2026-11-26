package com.synder.cruise.security

import com.synder.cruise.security.jwt.JwtTokenProvider
import com.synder.cruise.settings.service.SettingsService
import com.synder.cruise.shared.crypto.service.EncryptionService
import java.io.File
import kotlin.reflect.full.findAnnotation
import kotlin.reflect.full.primaryConstructor
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.env.YamlPropertySourceLoader
import org.springframework.core.io.FileSystemResource

/**
 * JWT_SECRET signs every sign-in token, and only JwtTokenProvider reads it; DATA_ENCRYPTION_KEY encrypts the stored
 * secrets, and only EncryptionService reads it. Neither has a default in the code — a key anyone can read in the
 * repository, one configuration edit away from a portal that quietly used it. With either not configured the portal must
 * not start at all.
 */
class JwtSecretSourceTest {
    @Test
    fun `no bean that reads the JWT secret or the data key has a key of its own to fall back to`() {
        val placeholders =
            listOf(JwtTokenProvider::class, EncryptionService::class, SettingsService::class)
                .flatMap { it.primaryConstructor!!.parameters }
                .mapNotNull { it.findAnnotation<Value>()?.value }

        assertThat(placeholders.filter { "jwt.secret" in it }).containsExactly("\${jwt.secret}")
        assertThat(placeholders.filter { "DATA_ENCRYPTION_KEY" in it }).containsExactly("\${DATA_ENCRYPTION_KEY:}")
    }

    /**
     * No profile is the default: a portal that names nothing gets no profile's settings, and its `jwt.secret` is
     * `JWT_SECRET` or the portal does not start.
     */
    @Test
    fun `no profile is the default, so a portal that names nothing has no signing key of the repository's`() {
        val settings = File("src/main/resources/application.yml").readText()

        assertThat(settings).contains("active: \${SPRING_PROFILES_ACTIVE:}").doesNotContain("SPRING_PROFILES_ACTIVE:dev")
        assertThat(settings).contains("secret: \${JWT_SECRET}\n")
    }

    /**
     * The dev profile names no signing key, no data key and no database login: the file is in the repository, and a key written there
     * is a key everyone has. Only names are looked up and only yes or no is reported — on a developer's machine the file
     * may be their own copy, whose values belong in no test report.
     */
    @Test
    fun `the dev profile holds no signing key, no data key and no database login`() {
        val dev =
            YamlPropertySourceLoader()
                .load("application-dev.yml", FileSystemResource("src/main/resources/application-dev.yml"))
                .single()

        for (name in listOf("jwt.secret", "DATA_ENCRYPTION_KEY", "spring.datasource.username", "spring.datasource.password")) {
            assertThat(dev.containsProperty(name)).describedAs(name).isFalse()
        }
    }

    /**
     * Gradle's bootRun gives a local run none of them: whoever starts the portal sets `JWT_SECRET`, `DATA_ENCRYPTION_KEY`,
     * `DB_USERNAME` and `DB_PASSWORD` themselves, so no key and no login is written into the build either.
     */
    @Test
    fun `the local launcher supplies no signing key, no data key and no database login`() {
        val bootRun = File("build.gradle").readText().substringAfter("bootRun {").substringBefore("\n}")

        assertThat(Regex("""environment '(\w+)'""").findAll(bootRun).map { it.groupValues[1] }.toList())
            .containsExactly("CRUISE_PROCESS_HARDENING", "ALLOWED_EMAIL_DOMAINS")
    }

    /** The stack a newcomer starts first (docker/docker-compose.yml) runs the dev profile: with a key of its owner's, on this machine. */
    @Test
    fun `the quick-start stack signs with its owner's key and publishes its ports on this machine`() {
        val compose = File("../docker/docker-compose.yml").readText()

        assertThat(compose).contains("JWT_SECRET: \${JWT_SECRET:?")
        val published =
            Regex("""^\s*- "([^"]+)"\s*$""", RegexOption.MULTILINE)
                .findAll(compose)
                .map { it.groupValues[1] }
                .toList()
        assertThat(published)
            .hasSize(3)
            .allMatch { it.startsWith("127.0.0.1:") || it.startsWith("\${BIND_ADDRESS:-127.0.0.1}:") }
        assertThat(File("../.env.example").readText()).contains("\nJWT_SECRET=\n").contains("BIND_ADDRESS=127.0.0.1")
    }
}
