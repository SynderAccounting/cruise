package com.synder.cruise.delivery.execution.domain

import com.synder.cruise.delivery.domain.PhaseExecution
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.time.Instant
import java.util.UUID
import org.hibernate.annotations.ColumnTransformer
import org.hibernate.annotations.TenantId

/**
 * The exact prompt a local session was started with, and which template of each key it was rendered with
 * — `{KEY: {source, version}}`, a built-in one with its text's `hash` too (once runs kept it), empty for a prompt no
 * template went into. One per run ([PhaseExecution]), written when the run is opened; a run that never started takes it
 * with it.
 */
@Entity
@Table(name = "session_prompts")
class SessionPrompt(
    @Column(name = "execution_id", nullable = false, updatable = false)
    val executionId: UUID,
    @Column(nullable = false, updatable = false, columnDefinition = "text")
    val prompt: String,
    @ColumnTransformer(write = "CAST(? AS jsonb)")
    @Column(nullable = false, updatable = false, columnDefinition = "jsonb")
    val templates: String,
    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant = Instant.now(),
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(updatable = false, nullable = false)
    val id: UUID? = null,
) {
    /** The project the run belongs to: filled from the tenant, as every project's row is. */
    @TenantId
    @Column(name = "project_id", nullable = false, updatable = false)
    var projectId: UUID? = null
}
