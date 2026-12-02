package com.synder.cruise.skills.service

import java.io.File
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/**
 * A plugin's skills are read only where a plugin keeps them — the folders of `skills/`, the paths its manifest names, its root when it is
 * one skill — and the rest of it is counted, not installed; its skills name their folder as the session sees it.
 */
class PluginFoldersTest {
    @TempDir lateinit var tmp: File

    private val root get() = File(tmp, "plugin")

    @Test
    fun `skills are read from skills, the manifest's paths, and the root only when it is one skill`() {
        file("skills/review/SKILL.md")
        file("skills/empty/README.md")
        file("extra/lint/SKILL.md")
        file("single/SKILL.md")
        file("docs/SKILL.md")
        file("SKILL.md")

        val folders = PluginFolders.skillsOf(root.toPath(), PluginComponents(skills = listOf("./extra", "./single")))

        assertThat(folders).containsExactly("skills/review", "extra/lint", "single")
        assertThat(
            PluginFolders.skillsOf(
                File(tmp, "one")
                    .also {
                        File(it, "SKILL.md").apply { parentFile.mkdirs() }.writeText("x")
                    }.toPath(),
                PluginComponents.NONE,
            ),
        ).describedAs("a plugin with a root SKILL.md and no skills/ is one skill")
            .containsExactly("")
        assertThatThrownBy { PluginFolders.skillsOf(root.toPath(), PluginComponents(skills = listOf("../outside"))) }
            .isInstanceOf(CollectionProblem::class.java)
            .hasMessageStartingWith("The plugin's manifest names ../outside for skills")
        assertThatThrownBy { PluginFolders.skillsOf(root.toPath(), PluginComponents(skills = listOf("./nowhere"))) }
            .hasMessage("The plugin's manifest names ./nowhere for skills: it is no folder of the plugin")
    }

    @Test
    fun `what is not installed is counted`() {
        file("skills/review/SKILL.md")
        file("commands/fix.md")
        file("commands/deep/explain.md")
        file("commands/notes.txt")
        file("more-commands/x.md")
        file("agents/reviewer.md")
        file(".mcp.json", """{"mcpServers": {"github": {}, "docs": {}}}""")
        file("servers.json", """{"mcpServers": {"docs": {}, "jira": {}}}""")
        file(".lsp.json", "{}")
        File(root, "output-styles").mkdirs()

        val leftOut =
            PluginLeftOut.of(
                root.toPath(),
                PluginComponents(
                    commands = listOf("./more-commands", "../escape"),
                    mcpFiles = listOf("./servers.json"),
                    mcpServers = setOf("inline"),
                ),
            )

        assertThat(leftOut.commands).isEqualTo(3)
        assertThat(leftOut.agents).isEqualTo(1)
        assertThat(leftOut.hooks).isFalse()
        assertThat(leftOut.mcpServers).describedAs("github, docs, jira and inline").isEqualTo(4)
        assertThat(leftOut.other).containsExactly("LSP servers", "output styles")
        assertThat(PluginLeftOut.of(root.toPath(), PluginComponents(hooks = true)).hooks).isTrue()
    }

    @Test
    fun `a skill's markdown names the collection's folder where it named the plugin's, and nothing else changes`() {
        file("skills/review/SKILL.md", "Run \${CLAUDE_PLUGIN_ROOT}/bin/check and \${CLAUDE_PLUGIN_ROOT}/x.\n")
        file("skills/review/deep/notes.md", "\${CLAUDE_PLUGIN_ROOT}")
        file("skills/review/run.sh", "\${CLAUDE_PLUGIN_ROOT}/bin/check")
        file("commands/fix.md", "\${CLAUDE_PLUGIN_ROOT}/bin/fix")

        val grown = PluginRootText.place(root.toPath(), listOf("skills/review"), "/srv/library/42")

        assertThat(File(root, "skills/review/SKILL.md").readText()).isEqualTo("Run /srv/library/42/bin/check and /srv/library/42/x.\n")
        assertThat(File(root, "skills/review/deep/notes.md").readText()).isEqualTo("/srv/library/42")
        assertThat(File(root, "skills/review/run.sh").readText()).describedAs("a skill's markdown only").contains("\${CLAUDE_PLUGIN_ROOT}")
        assertThat(File(root, "commands/fix.md").readText()).describedAs("not a skill's folder").contains("\${CLAUDE_PLUGIN_ROOT}")
        assertThat(grown).isEqualTo(3L * ("/srv/library/42".length - "\${CLAUDE_PLUGIN_ROOT}".length))
    }

    private fun file(
        path: String,
        text: String = "---\nname: ${path.substringBeforeLast('/').substringAfterLast('/')}\ndescription: A skill.\n---\n",
    ) {
        File(root, path).apply { parentFile.mkdirs() }.writeText(text)
    }
}
