package com.synder.cruise.sources.collector.domain

import com.synder.cruise.shared.jpa.ProjectScopedEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Table
import java.util.UUID

/**
 * One thing a snapshot holds — or wanted and could not load, with what went wrong. Written once, as the collection goes,
 * and never changed: the record of what a phase reading the snapshot had in front of it.
 */
@Entity
@Table(name = "source_items")
class SourceItem(
    @Column(name = "snapshot_id", nullable = false, updatable = false)
    val snapshotId: UUID,
    /** What it is, once per snapshot: `jira:ACME-1`, `jira-attachment:10001`, `figma:<file>:<node>`, `repository:core`. */
    @Column(name = "source_id", nullable = false, updatable = false, length = 500)
    val sourceId: String,
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false, length = 30)
    val kind: SourceItemKind,
    /** What a person calls it: `ACME-1 — Summary`, the file's name, `core @ production`. */
    @Column(columnDefinition = "text", updatable = false)
    val title: String? = null,
    /** Where it came from: the link, the issue key, the repository. */
    @Column(columnDefinition = "text", updatable = false)
    val ref: String? = null,
    /** Its file, relative to the snapshot's folder; null when nothing was saved. */
    @Column(length = 1000, updatable = false)
    val path: String? = null,
    /** The version it was read at: a repository's commit, a Figma file's version. */
    @Column(length = 100, updatable = false)
    val revision: String? = null,
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false, length = 20)
    val status: SourceItemStatus,
    /** Why the snapshot wanted it: "the task", "attached to the issue", "linked from Comments". */
    @Column(nullable = false, columnDefinition = "text", updatable = false)
    val reason: String,
    /** What went wrong, when it is not loaded. */
    @Column(columnDefinition = "text", updatable = false)
    val problem: String? = null,
    /** Who loaded it: "collector" — later, the phase that asked for it. */
    @Column(name = "loaded_by", nullable = false, length = 100, updatable = false)
    val loadedBy: String,
    @Column(name = "size_bytes", updatable = false)
    val sizeBytes: Long? = null,
    /** The run that asked for it after the collection; null for what the collection took by itself. */
    @Column(name = "execution_id", updatable = false)
    val executionId: UUID? = null,
) : ProjectScopedEntity()
