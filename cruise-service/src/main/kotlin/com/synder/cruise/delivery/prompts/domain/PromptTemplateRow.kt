package com.synder.cruise.delivery.prompts.domain

import com.synder.cruise.delivery.prompts.PromptKey
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.time.Instant
import java.util.UUID

/**
 * One saved version of a template: an organization's ([projectId] null) or one of its projects'. Versions count
 * per level and key from 1 and are never changed or deleted — the history is every row. The current template of a level is
 * its highest version; a [body] of null is a reset, "follow the level above", so that level has no template of its own.
 * No tenant filters the table: an organization's rows belong to no project, and every read names the organization.
 */
@Entity
@Table(name = "prompt_templates")
class PromptTemplateRow(
    @Column(name = "org_id", nullable = false, updatable = false)
    val orgId: UUID,
    @Column(name = "project_id", updatable = false)
    val projectId: UUID?,
    /** The [PromptKey]'s name — a later release may add keys, so the column does not list them. */
    @Column(name = "prompt_key", nullable = false, updatable = false, length = 40)
    val promptKey: String,
    @Column(nullable = false, updatable = false)
    val version: Int,
    @Column(updatable = false, columnDefinition = "text")
    val body: String?,
    @Column(name = "created_by", updatable = false)
    val createdBy: UUID? = null,
    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant = Instant.now(),
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(updatable = false, nullable = false)
    val id: UUID? = null,
)
