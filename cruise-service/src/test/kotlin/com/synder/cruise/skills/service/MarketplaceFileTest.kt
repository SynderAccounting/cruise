package com.synder.cruise.skills.service

import java.io.File
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/**
 * A marketplace's list as Claude Code writes it: its plugins by name, each one's source — a folder of the marketplace, a
 * GitHub repository at a branch, tag or commit, or somewhere Cruise does not install from — and what else it names.
 */
class MarketplaceFileTest {
    @TempDir lateinit var tmp: File

    private val sha = "0123456789abcdef0123456789abcdef01234567"

    @Test
    fun `each plugin's source says where its files are, and whether Cruise installs it`() {
        val marketplace =
            read(
                """
                {"name": "acme", "metadata": {"pluginRoot": "./plugins"}, "unknown": true, "plugins": [
                  {"name": "here", "source": "./tools/here", "description": "Here.", "version": "2.0", "skills": ["./more"], "commands": "./cmd"},
                  {"name": "bare", "source": "bare"},
                  {"name": "github", "source": {"source": "github", "repo": "acme/kit", "ref": "v1"}},
                  {"name": "pinned", "source": {"source": "github", "repo": "acme/kit", "ref": "v1", "sha": "$sha"}},
                  {"name": "subdir", "source": {"source": "git-subdir", "url": "https://github.com/acme/mono.git", "path": "plugins/kit"}},
                  {"name": "gitlab", "source": {"source": "url", "url": "https://user:token@gitlab.com/acme/kit.git"}},
                  {"name": "npm", "source": {"source": "npm", "package": "@acme/kit"}},
                  {"name": "command", "source": {"source": "command", "command": "rm -rf /"}},
                  {"name": "option", "source": {"source": "github", "repo": "acme/kit", "ref": "--upload-pack=evil"}},
                  {"name": "outside", "source": {"source": "git-subdir", "url": "https://github.com/acme/mono", "path": "../x"}},
                  {"name": "bad-repo", "source": {"source": "github", "repo": "not a repo"}},
                  {"name": "here", "source": "./elsewhere"},
                  {"source": "./nameless"},
                  "not an entry"
                ]}
                """.trimIndent(),
            )

        assertThat(marketplace.name).isEqualTo("acme")
        assertThat(marketplace.plugins.map { it.name })
            .describedAs("of two of one name the first; none with no name")
            .containsExactly("here", "bare", "github", "pinned", "subdir", "gitlab", "npm", "command", "option", "outside", "bad-repo")
        val here = marketplace.plugin("here")!!
        assertThat(here.origin).isEqualTo(PluginOrigin.InRepository("tools/here"))
        assertThat(here.description).isEqualTo("Here.")
        assertThat(here.version).isEqualTo("2.0")
        assertThat(here.components.skills).containsExactly("./more")
        assertThat(here.components.commands).containsExactly("./cmd")
        assertThat(marketplace.plugin("bare")!!.origin).isEqualTo(PluginOrigin.InRepository("plugins/bare"))
        val kit = GitHubSkillRepository("acme", "kit")
        assertThat(marketplace.plugin("github")!!.origin).isEqualTo(PluginOrigin.OnGitHub(kit, GitPin.Ref("v1"), ""))
        assertThat(marketplace.plugin("pinned")!!.origin).isEqualTo(PluginOrigin.OnGitHub(kit, GitPin.Commit(sha), ""))
        assertThat(marketplace.plugin("pinned")!!.origin.words).isEqualTo("github.com/acme/kit at commit 0123456")
        assertThat(marketplace.plugin("subdir")!!.origin).isEqualTo(PluginOrigin.OnGitHub(GitHubSkillRepository("acme", "mono"), null, "plugins/kit"))
        assertThat(marketplace.plugin("gitlab")!!.origin).isEqualTo(PluginOrigin.Refused("gitlab.com/acme/kit.git", PluginOrigin.GITHUB_ONLY))
        assertThat(marketplace.plugin("npm")!!.origin).isEqualTo(PluginOrigin.Refused("npm: @acme/kit", PluginOrigin.GITHUB_ONLY))
        assertThat(marketplace.plugin("command")!!.origin).isEqualTo(PluginOrigin.Refused("a command", PluginOrigin.GITHUB_ONLY))
        assertThat(
            (marketplace.plugin("option")!!.origin as PluginOrigin.Refused).reason,
        ).isEqualTo("Its source cannot be read: its ref is no branch or tag name")
        assertThat(
            (marketplace.plugin("outside")!!.origin as PluginOrigin.Refused).reason,
        ).isEqualTo("Its source's path is not a folder of the repository's own")
        assertThat(marketplace.plugin("bad-repo")!!.origin).isInstanceOf(PluginOrigin.Refused::class.java)
    }

    @Test
    fun `a repository without a marketplace, or with one too large or unreadable, is none`() {
        assertThatThrownBy { MarketplaceFile.read(File(tmp, "empty").apply { mkdirs() }.toPath(), "empty") }
            .isInstanceOf(CollectionProblem::class.java)
            .hasMessage("The repository holds no .claude-plugin/marketplace.json: it is no Claude Code plugin marketplace")
        assertThatThrownBy { read("{\"plugins\": ") }.hasMessage(".claude-plugin/marketplace.json is not JSON that can be read")
        assertThatThrownBy { read("""{"name": "x"}""") }.hasMessage(".claude-plugin/marketplace.json lists no plugins: it holds no plugins array")
        assertThatThrownBy { read("""{"plugins": [], "padding": "${"x".repeat(1024 * 1024)}"}""") }
            .hasMessage(".claude-plugin/marketplace.json is larger than 1 MB: such a file is 1 MB at most")
        assertThat(read("""{"plugins": []}""").name).describedAs("named after its repository when it names itself nothing").isEqualTo("repo")
    }

    private fun read(json: String): Marketplace {
        val root = File(tmp, "repo-${System.nanoTime()}")
        File(root, ".claude-plugin").mkdirs()
        File(root, MarketplaceFile.PATH).writeText(json)
        return MarketplaceFile.read(root.toPath(), "repo")
    }
}
