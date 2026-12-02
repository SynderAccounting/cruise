package com.synder.cruise.skills.service

import com.synder.cruise.skills.domain.Skill
import com.synder.cruise.skills.domain.SkillStatus
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * Which row of a collection each skill an update finds keeps: by name and folder first, then by name, a row kept once at
 * most — and in a look-up per skill, so a collection of many skills is matched at once.
 */
class SkillRowMatchTest {
    private val collectionId = UUID.randomUUID()

    @Test
    fun `a skill keeps the row of its name and folder first, then a row of its name, each row kept once`() {
        val investigate = row("investigate", "investigate")
        val movedAway = row("review", "review")
        val twin = row("Review", "old/review")
        val gone = row("qa", "qa")
        val found =
            listOf(
                scanned("investigate", "investigate"),
                scanned("review", "skills/review"),
                scanned("REVIEW", "old/review"),
                scanned("careful", "careful"),
            )

        val match = SkillRowMatch.of(listOf(investigate, movedAway, twin, gone), found)

        assertThat(match.rowOf(found[0])).isSameAs(investigate)
        assertThat(match.rowOf(found[2])).describedAs("its name and folder win over a match by name").isSameAs(twin)
        assertThat(match.rowOf(found[1])).describedAs("then a row of its name no other skill keeps").isSameAs(movedAway)
        assertThat(match.rowOf(found[3])).isNull()
        assertThat(listOf(investigate, movedAway, twin, gone).filterNot(match::keeps)).containsExactly(gone)
    }

    @Test
    fun `a collection of many skills is matched in a look-up per skill`() {
        val rows = (0 until 20_000).map { row("skill-$it", "folder-$it") }
        val found = (0 until 20_000).map { scanned("skill-$it", "moved/folder-$it") }

        val started = System.nanoTime()
        val match = SkillRowMatch.of(rows, found)

        assertThat((System.nanoTime() - started) / 1_000_000).describedAs("milliseconds").isLessThan(5_000)
        assertThat(found.map { match.rowOf(it) }).containsExactlyElementsOf(rows)
    }

    private fun row(
        name: String,
        path: String,
    ) = Skill(
        orgId = UUID.randomUUID(),
        collectionId = collectionId,
        name = name,
        description = "What $name does.",
        path = path,
        hasScripts = false,
        status = SkillStatus.READY,
        id = UUID.randomUUID(),
    )

    private fun scanned(
        name: String,
        path: String,
    ) = ScannedSkill(name, "What $name does.", path, hasScripts = false)
}
