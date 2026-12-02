package com.synder.cruise.skills.service

import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/**
 * What a collection holds: every `SKILL.md` four levels deep at most, outside `.git` and `node_modules`, each named as a
 * session invokes it, with its description — or the reason it cannot be used — and whether it runs scripts; and whether
 * the collection needs setting up on the server.
 */
class SkillScannerTest {
    @TempDir lateinit var root: File

    @Test
    fun `every SKILL md down to four levels is a skill, none under git or node_modules`() {
        skill("investigate", "investigate")
        skill("skills/brainstorming", "brainstorming")
        skill("a/b/deep", "deep")
        skill("a/b/c/too-deep", "too-deep")
        skill(".git/hooks", "hooked")
        skill("node_modules/pkg", "packaged")
        File(root, "README.md").writeText("# Skills\n")

        val scan = SkillScanner.scan(root, rootName = "gstack")

        assertThat(scan.skills.map { it.path to it.name }).containsExactly(
            "a/b/deep" to "deep",
            "investigate" to "investigate",
            "skills/brainstorming" to "brainstorming",
        )
        assertThat(scan.skills).allSatisfy { assertThat(it.error).isNull() }
        assertThat(scan.needsSetup).isFalse()
    }

    @Test
    fun `the root's SKILL md is the collection's own skill, named by its front matter or the repository`() {
        skill("", "gstack")
        assertThat(
            SkillScanner
                .scan(root, rootName = "anything")
                .skills
                .single()
                .let { it.path to it.name },
        ).isEqualTo("" to "gstack")

        File(root, "SKILL.md").writeText("---\ndescription: The whole toolkit.\n---\n")
        assertThat(
            SkillScanner
                .scan(root, rootName = "gstack")
                .skills
                .single()
                .name,
        ).isEqualTo("gstack")

        val archive = SkillScanner.scan(root, rootName = null).skills.single()
        assertThat(archive.error).isEqualTo("The SKILL.md at the collection's root names no skill: give it a name in its front matter")
    }

    @Test
    fun `a skill with no description, a name taken in the collection or no usable name says why`() {
        File(root, "plain/SKILL.md").apply { parentFile.mkdirs() }.writeText("---\nname: plain\n---\nNo description.\n")
        skill("first/review", "review")
        skill("second/review", "Review")
        skill("spaced", "release notes")
        skill("bad name!", "Bad Name!")
        File(root, "broken/SKILL.md").apply { parentFile.mkdirs() }.writeText("---\ndescription: [unclosed\n---\n")

        val byPath = SkillScanner.scan(root, rootName = "own").skills.associateBy { it.path }

        assertThat(byPath.getValue("plain").error).isEqualTo("SKILL.md has no description: a session would not know when to use it")
        assertThat(byPath.getValue("first/review").error).isNull()
        assertThat(byPath.getValue("second/review").error)
            .isEqualTo("Another SKILL.md of this collection, in first/review, is named review: a session could not tell them apart")
        assertThat(byPath.getValue("spaced").let { it.name to it.error }).isEqualTo("spaced" to null)
        assertThat(byPath.getValue("bad name!").error).startsWith("\"Bad Name!\" cannot be a skill's name")
        assertThat(byPath.getValue("broken").error).startsWith("SKILL.md's front matter is not valid YAML")
    }

    @Test
    fun `a skill runs scripts with an executable file or a scripts or bin folder, and a setup script at the root needs setting up`() {
        skill("reads", "reads")
        File(root, "reads/notes.md").writeText("notes")
        skill("runs", "runs")
        executable(File(root, "runs/tools/check.sh").apply { parentFile.mkdirs() }.apply { writeText("#!/bin/sh\n") })
        skill("scripted", "scripted")
        File(root, "scripted/scripts").mkdirs()
        skill("binned", "binned")
        File(root, "binned/bin").mkdirs()
        File(root, "setup").writeText("#!/bin/sh\n")

        val scan = SkillScanner.scan(root, rootName = "own")

        assertThat(scan.skills.associate { it.name to it.hasScripts }).isEqualTo(
            mapOf("binned" to true, "reads" to false, "runs" to true, "scripted" to true),
        )
        assertThat(scan.needsSetup).isTrue()
    }

    /**
     * A skill is listed with every read of the library: its description is kept at Claude Code's own cut, and nothing of it
     * holds a control character the database refuses — a NUL a YAML escape makes.
     */
    @Test
    fun `a long description is cut, and a control character is refused in a name and dropped from a description`() {
        val long = "Reads the logs. ".repeat(200)
        File(root, "long/SKILL.md").apply { parentFile.mkdirs() }.writeText("---\nname: long\ndescription: \"$long\"\n---\n")
        File(root, "nul/SKILL.md").apply { parentFile.mkdirs() }.writeText("---\nname: \"nu\\0l\"\ndescription: What \"nul\" does.\n---\n")
        File(root, "bell/SKILL.md").apply { parentFile.mkdirs() }.writeText("---\nname: bell\ndescription: \"Rings\\a once.\\nThen\\tstops.\"\n---\n")
        File(root, "lost/SKILL.md").apply { parentFile.mkdirs() }.writeText("---\nname: \"lo\\0st\\x01\"\ndescription: Lost.\n---\n")

        val byPath = SkillScanner.scan(root, rootName = "own").skills.associateBy { it.path }

        val description = byPath.getValue("long").description!!
        assertThat(description).hasSize(SkillFileReader.MAX_DESCRIPTION).endsWith("…").startsWith("Reads the logs. Reads")
        assertThat(byPath.getValue("nul").error).startsWith("SKILL.md names its skill with a control character")
        assertThat(byPath.getValue("nul").name).describedAs("its folder's name, kept as its row's").isEqualTo("nul")
        assertThat(byPath.getValue("bell").description).isEqualTo("Rings once.\nThen\tstops.")
        assertThat(byPath.getValue("lost").name).doesNotContain("\u0000", "\u0001").isEqualTo("lost")
        assertThat(byPath.values.mapNotNull { it.error }).allSatisfy { assertThat(it).doesNotContain("\u0000") }
    }

    private fun skill(
        folder: String,
        name: String,
    ) {
        File(File(root, folder), "SKILL.md")
            .apply { parentFile.mkdirs() }
            .writeText("---\nname: $name\ndescription: What $name does.\n---\n# $name\n")
    }

    private fun executable(file: File) = Files.setPosixFilePermissions(file.toPath(), PosixFilePermissions.fromString("rwxr-xr-x"))
}
