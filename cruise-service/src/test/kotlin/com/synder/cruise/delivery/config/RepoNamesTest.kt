package com.synder.cruise.delivery.config

import java.io.File
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.Mockito

/**
 * A repository is named, never located: its directory is the project's root plus its name. A name that is a path would
 * take the portal's git and an agent's working directory into another project's clones.
 */
class RepoNamesTest {
    private val paths =
        listOf("..", ".", "../other-project/core", "core/../../x", "a/b", "a\\b", "/etc", "", " core", "core ", "-upload-pack", "co re", "core\n")

    @Test
    fun `a name is GitHub's alphabet and one path segment`() {
        for (name in listOf(
            "core",
            "accounting-ui",
            "web_app",
            ".github",
            "v2.api",
            "A1",
        )) {
            assertThat(RepoNames.isName(name)).describedAs(name).isTrue()
        }
        for (path in paths) assertThat(RepoNames.isName(path)).describedAs("\"$path\"").isFalse()
        assertThat(RepoNames.isName("a".repeat(100))).isTrue()
        assertThat(RepoNames.isName("a".repeat(101))).isFalse()
    }

    @Test
    fun `a repository's directory is a direct child of the root, and nothing that is not a name has one`() {
        val root = File("/opt/repos/.projects/acme-web")

        assertThat(RepoNames.directory(root, "core")).isEqualTo(File(root, "core"))
        assertThat(RepoNames.directory(root.path, "core").parentFile).isEqualTo(root)
        for (path in paths) {
            assertThatThrownBy { RepoNames.directory(root, path) }
                .describedAs("\"$path\"")
                .isInstanceOf(IllegalArgumentException::class.java)
                .hasMessageContaining("is not a repository's name")
        }
    }

    @Test
    fun `the project's repositories are the names its setting holds, and an entry that is not a name is not one of them`() {
        val settings = Mockito.mock(DeliverySettingsResolver::class.java)
        Mockito.`when`(settings.getList(DeliverySettingKeys.TARGET_REPOS, emptyList())).thenReturn(listOf("core", "../other-project/core", "web"))

        assertThat(RepoNames.configured(settings)).containsExactly("core", "web")
    }

    @Test
    fun `a repository list or a primary repository with a path in it is refused when saved, naming the entry`() {
        val setting = RepoNamesSetting()

        assertThat(setting.validate(DeliverySettingKeys.TARGET_REPOS, """["core","accounting-ui"]""")).isEqualTo("""["core","accounting-ui"]""")
        assertThat(setting.validate(DeliverySettingKeys.TARGET_REPOS, "[]")).isEqualTo("[]")
        assertThat(setting.validate(DeliverySettingKeys.PRIMARY_REPO, "core")).isEqualTo("core")
        assertThat(setting.validate(DeliverySettingKeys.PRIMARY_REPO, "")).isEqualTo("")
        assertThatThrownBy { setting.validate(DeliverySettingKeys.TARGET_REPOS, """["core","../other-project/core"]""") }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessage(
                "delivery.target-repos: \"../other-project/core\" is not a repository's name: " +
                    "letters, digits, '.', '_' and '-' only, and it does not start with '-'",
            )
        assertThatThrownBy { setting.validate(DeliverySettingKeys.PRIMARY_REPO, "..") }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageStartingWith("delivery.primary-repo: \"..\" is not a repository's name")
    }

    @Test
    fun `another setting passes untouched`() {
        assertThat(RepoNamesSetting().validate(DeliverySettingKeys.BASE_BRANCH, "../x")).isEqualTo("../x")
    }
}
