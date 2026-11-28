package com.synder.cruise.delivery.docs

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * One document, three possible homes. The order is the whole point: the store is where documents are
 * written now, the worktree is where a session's fresh work sits before it is harvested, and the branch
 * is where every task that predates the store keeps its documents.
 */
class PhaseDocumentSourcesTest {
    @Test
    fun `the store wins over the worktree and the branch`() {
        val resolved =
            PhaseDocumentSources.resolve(
                fromStore = "stored" to "s3",
                fromDisk = "on disk",
                fromBranch = "on the branch",
            )

        assertThat(resolved).isEqualTo(PhaseDocumentSources.Resolved("stored", "s3"))
    }

    @Test
    fun `the worktree answers when the store has nothing, and says so`() {
        val resolved =
            PhaseDocumentSources.resolve(fromStore = null, fromDisk = "on disk", fromBranch = "on the branch")

        assertThat(resolved).isEqualTo(PhaseDocumentSources.Resolved("on disk", "worktree"))
    }

    @Test
    fun `the branch answers last`() {
        val resolved = PhaseDocumentSources.resolve(fromStore = null, fromDisk = null, fromBranch = "on the branch")

        assertThat(resolved).isEqualTo(PhaseDocumentSources.Resolved("on the branch", "github"))
    }

    @Test
    fun `nothing anywhere is nothing`() {
        assertThat(PhaseDocumentSources.resolve(null, null, null)).isNull()
    }
}
