package com.synder.cruise.skills.domain

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.time.Instant
import java.util.UUID

/**
 * A set of skills an organization installed in one go: every `SKILL.md` of a public GitHub repository at the commit read
 * ([sourceRef]), the skills of a Claude Code plugin a marketplace on GitHub lists ([pluginName]) — the plugin's whole
 * folder, at the commit of the repository holding it — or every `SKILL.md` of an uploaded archive. Its [name] is the
 * organization's own, in any case. [status] says whether its
 * files are in place: READY once an install put them there, FAILED when the first install could not — [error] says why,
 * and also why the last update failed while the files of the one before stay READY.
 *
 * The [id] is given before the row is stored: the collection's directory is named by it. No tenant filters the table:
 * every read names the organization. A collection is for all of the organization's projects or for some ([allProjects]):
 * a project it is not for neither picks its skills nor reads its files.
 */
@Entity
@Table(name = "skill_collections")
class SkillCollection(
    @Id
    @Column(updatable = false, nullable = false)
    val id: UUID,
    @Column(name = "org_id", nullable = false, updatable = false)
    val orgId: UUID,
    @Column(nullable = false, length = 80)
    val name: String,
    @Enumerated(EnumType.STRING)
    @Column(name = "source_type", nullable = false, updatable = false, length = 16)
    val sourceType: SkillSourceType,
    /** The repository's address, `https://github.com/{owner}/{repo}`; for an archive, the name of the file last uploaded. */
    @Column(name = "source_url", length = 500)
    var sourceUrl: String?,
    /** The commit the repository was read at; null for an archive, and for an install that never read one. */
    @Column(name = "source_ref", length = 64)
    var sourceRef: String? = null,
    /** Whether its root has a setup script: a skill of it may need something set up on the server before it works. */
    @Column(name = "needs_setup", nullable = false)
    var needsSetup: Boolean = false,
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    var status: SkillStatus,
    @Column(columnDefinition = "text")
    var error: String? = null,
    /** The email of whoever installed it. */
    @Column(name = "installed_by", updatable = false, length = 255)
    val installedBy: String?,
    @Column(name = "installed_at", nullable = false, updatable = false)
    val installedAt: Instant = Instant.now(),
    /** When an update last worked; null until one did. */
    @Column(name = "updated_at")
    var updatedAt: Instant? = null,
    /** Whether every project of the organization may use it; false: only those listed for it (`skill_collection_projects`). */
    @Column(name = "all_projects", nullable = false)
    var allProjects: Boolean = true,
    /** The bytes of its files, which the organization's room for skills counts. */
    @Column(name = "size_bytes", nullable = false)
    var sizeBytes: Long = 0,
    /** The newest commit its source would install now, as last read ([checkedAt]); null until a check, an install or an update read it. */
    @Column(name = "newest_commit", length = 64)
    var newestCommit: String? = null,
    /** When [newestCommit] was read. */
    @Column(name = "checked_at")
    var checkedAt: Instant? = null,
    /** For a PLUGIN, the plugin's name in its marketplace — [sourceUrl] — which every update finds it by; null otherwise. */
    @Column(name = "plugin_name", updatable = false, length = 120)
    val pluginName: String? = null,
)
