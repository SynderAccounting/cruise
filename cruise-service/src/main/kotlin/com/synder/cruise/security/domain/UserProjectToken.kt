package com.synder.cruise.security.domain

import com.synder.cruise.shared.jpa.BaseEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Table
import java.util.UUID

/**
 * A person's GitHub token for one project: their work in the
 * project runs under it, and under the portal's shared token in a project they saved none for — a token belongs to one
 * project, and there is no account-level one to fall back on. [githubToken] is stored
 * encrypted ([com.synder.cruise.shared.crypto.service.EncryptionService]), never blank — clearing it deletes the row. No tenant
 * filters it: it is a person's, not a project's data, read by person and project
 * ([com.synder.cruise.security.service.UserTokenService]).
 */
@Entity
@Table(name = "user_project_tokens")
class UserProjectToken(
    @Column(name = "user_id", nullable = false, updatable = false)
    val userId: UUID,
    @Column(name = "project_id", nullable = false, updatable = false)
    val projectId: UUID,
    @Column(name = "github_token", nullable = false, length = 1000)
    var githubToken: String,
) : BaseEntity()
