package com.synder.cruise.skills.service

import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.skills.domain.PhaseList
import com.synder.cruise.skills.domain.Skill
import com.synder.cruise.skills.domain.SkillCollection
import com.synder.cruise.skills.domain.SkillSourceType
import com.synder.cruise.skills.domain.SkillStatus
import com.synder.cruise.skills.repository.SkillCollectionProjectRepository
import com.synder.cruise.skills.repository.SkillCollectionRepository
import com.synder.cruise.skills.repository.SkillRepository
import java.nio.file.Path
import java.util.Optional
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.SimpleTransactionStatus

/**
 * An updated collection's rows made what its files hold: the kept rows keep their marks, the others go, and the whole is
 * written once, as its transaction ends — not row by row.
 */
class CollectionRowsTest {
    private val orgId = UUID.randomUUID()
    private val id = UUID.randomUUID()
    private val collections = mock(SkillCollectionRepository::class.java)
    private val skills = mock(SkillRepository::class.java)
    private val transactions =
        mock(PlatformTransactionManager::class.java).also { `when`(it.getTransaction(any())).thenReturn(SimpleTransactionStatus()) }
    private val rows = CollectionRows(collections, skills, mock(SkillCollectionProjectRepository::class.java), transactions)

    @Test
    fun `an update writes its rows once, keeping the marks of the skills it keeps`() {
        val investigate = row("investigate").apply { suggestedPhases = "RESEARCH" }
        val qa = row("qa")
        val collection =
            SkillCollection(
                id,
                orgId,
                "gstack",
                SkillSourceType.GITHUB,
                "https://github.com/garrytan/gstack",
                status = SkillStatus.READY,
                installedBy = null,
            )
        `when`(collections.findById(id)).thenReturn(Optional.of(collection))
        `when`(skills.findByCollectionId(id)).thenReturn(listOf(investigate, qa))
        val found = (listOf("investigate") + (1..50).map { "skill-$it" }).map { ScannedSkill(it, "What $it does.", it, hasScripts = false) }

        rows.sync(id, FetchedCollection(Path.of("/nowhere"), "https://github.com/garrytan/gstack", COMMIT, SkillScan(found, needsSetup = false), 100))

        @Suppress("UNCHECKED_CAST")
        val saved = ArgumentCaptor.forClass(Iterable::class.java) as ArgumentCaptor<Iterable<Skill>>
        verify(skills, times(1)).saveAll(saved.capture())
        verify(skills, never()).saveAndFlush(any())
        verify(skills).deleteAllInBatch(listOf(qa))
        val written = saved.value.toList()
        assertThat(written).hasSize(51)
        assertThat(written.first()).isSameAs(investigate)
        assertThat(PhaseList.of(written.first().suggestedPhases)).containsExactly(DeliveryPhase.RESEARCH)
        assertThat(written.drop(1).map { it.suggestedPhases }).containsOnly("")
        assertThat(collection.sourceRef).isEqualTo(COMMIT)
        assertThat(collection.newestCommit).isEqualTo(COMMIT)
    }

    private fun row(name: String) =
        Skill(
            orgId = orgId,
            collectionId = id,
            name = name,
            description = "What $name does.",
            path = name,
            hasScripts = false,
            status = SkillStatus.READY,
            id = UUID.randomUUID(),
        )

    private companion object {
        const val COMMIT = "0123456789abcdef0123456789abcdef01234567"
    }
}
