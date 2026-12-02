package com.synder.cruise.skills.service

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

/** What a `SKILL.md`'s YAML front matter says of the skill: its name and description, read safely, whatever the YAML's style. */
class SkillFrontMatterTest {
    @Test
    fun `a plain front matter gives the name and the description`() {
        val read = SkillFrontMatter.of("---\nname: investigate\ndescription: Root-cause investigation before any fix.\n---\n# Investigate\n")

        assertThat(read).isEqualTo(SkillFrontMatter("investigate", "Root-cause investigation before any fix."))
    }

    @Test
    fun `a block description, quotes, other keys, Windows line ends and a byte order mark all read`() {
        val gstack =
            """
            ---
            name: investigate
            version: 1.0.0
            description: |
              Systematic debugging with root cause investigation.
              Four phases: investigate, analyze, hypothesize, implement.
            allowed-tools:
              - Bash
              - Read
            ---
            Body.
            """.trimIndent()
        val quoted = "${Char(0xFEFF)}---\r\nname: \"brainstorming\"\r\ndescription: 'You MUST use this: before any creative work.'\r\n---\r\n"

        assertThat(SkillFrontMatter.of(gstack).description)
            .isEqualTo("Systematic debugging with root cause investigation.\nFour phases: investigate, analyze, hypothesize, implement.")
        assertThat(SkillFrontMatter.of(quoted)).isEqualTo(SkillFrontMatter("brainstorming", "You MUST use this: before any creative work."))
    }

    @Test
    fun `no front matter, a blank description and a value that is no text read as missing`() {
        assertThat(SkillFrontMatter.of("# Just a title\n\nSome text.\n")).isEqualTo(SkillFrontMatter(null, null))
        assertThat(SkillFrontMatter.of("---\nname: x\ndescription: \"  \"\n---\n")).isEqualTo(SkillFrontMatter("x", null))
        assertThat(SkillFrontMatter.of("---\nname: [a, b]\ndescription: 42\n---\n")).isEqualTo(SkillFrontMatter(null, "42"))
    }

    @Test
    fun `a front matter that cannot be read says why, and a YAML tag never builds anything`() {
        assertThatThrownBy { SkillFrontMatter.of("---\nname: x\ndescription: y\n") }.hasMessageContaining("no closing ---")
        assertThatThrownBy { SkillFrontMatter.of("---\ndescription: [unclosed\n---\n") }.hasMessageContaining("not valid YAML")
        assertThatThrownBy { SkillFrontMatter.of("---\n- a\n- b\n---\n") }.hasMessageContaining("not a set of keys")
        assertThatThrownBy {
            SkillFrontMatter.of("---\nname: x\ndescription: !!javax.script.ScriptEngineManager [!!java.net.URLClassLoader [[]]]\n---\n")
        }.hasMessageContaining("not valid YAML")
    }
}
