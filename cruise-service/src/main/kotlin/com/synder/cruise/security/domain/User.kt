package com.synder.cruise.security.domain

import com.synder.cruise.shared.jpa.BaseEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.FetchType
import jakarta.persistence.JoinColumn
import jakarta.persistence.JoinTable
import jakarta.persistence.ManyToMany
import jakarta.persistence.Table
import java.time.Instant
import java.util.UUID
import org.hibernate.annotations.DynamicUpdate

/**
 * A person's account. `@DynamicUpdate`: a save writes the columns it changed and no others, so a request that read the
 * account before a change of its credentials — a profile saved, a manager's rename or switch on the Members page — cannot
 * write back the password hash it read; the credentials version and the time of the change are never a save's to write.
 */
@Entity
@Table(name = "users")
@DynamicUpdate
class User(
    @Column(nullable = false, unique = true, length = 255)
    val email: String,
    @Column(length = 255)
    var password: String? = null,
    @Column(name = "first_name", length = 100)
    var firstName: String? = null,
    @Column(name = "last_name", length = 100)
    var lastName: String? = null,
    @Column(nullable = false)
    var enabled: Boolean = true,
    @Enumerated(EnumType.STRING)
    @Column(name = "auth_provider", nullable = false, length = 20)
    val authProvider: AuthProvider = AuthProvider.LOCAL,
    @ManyToMany(fetch = FetchType.EAGER)
    @JoinTable(
        name = "user_roles",
        joinColumns = [JoinColumn(name = "user_id")],
        inverseJoinColumns = [JoinColumn(name = "role_id")],
    )
    val roles: MutableSet<Role> = mutableSetOf(),
    /**
     * The project the person opened last: the portal opens it after sign-in, and a request of theirs that names
     * no project runs in it while they still reach it. Written by `UserRepository.updateLastProjectId` alone — mapped
     * `insertable = false, updatable = false` so a stale `save` of this entity (loaded before another tab's PUT and
     * committed after it) never writes this column back.
     */
    @Column(name = "last_project_id", insertable = false, updatable = false)
    var lastProjectId: UUID? = null,
    /**
     * When the address was shown to be its owner's: a sign-in Google verified, or the link the portal mailed to
     * it. Null until then — an account made by the sign-up form or by "Add person", or an older Google account not signed in since.
     */
    @Column(name = "email_verified_at")
    var emailVerifiedAt: Instant? = null,
    /**
     * When the account's credentials last changed, for the record: whether a token stands is [credentialsVersion]'s
     * to say. Null: never. Written with the version, by its statements alone (`UserRepository`), never by a save of this entity.
     */
    @Column(name = "credentials_changed_at", insertable = false, updatable = false)
    val credentialsChangedAt: Instant? = null,
    /**
     * The account's credentials version: a random positive number when the account is made — so an account made
     * again at a deleted one's address takes none of its tokens — and one more at every change of credentials: a password
     * reset, a confirmation link that sets a password, a Google sign-in taking over an account someone else gave a password,
     * the account disabled — each in the statement that makes the change
     * (`UserRepository`). A token of the portal's stands only while the version it carries is this one
     * ([com.synder.cruise.security.jwt.CredentialsVersion]). Never written by a save of this entity, so a save of an
     * account read before a change cannot put an old version back; a new account's object holds 0 until it is read again —
     * what reads its tokens' version reads the row.
     */
    @Column(name = "credentials_version", nullable = false, insertable = false, updatable = false)
    val credentialsVersion: Int = 0,
    /**
     * When the account last had tokens issued: a sign-in, Google's, the CLI's code, a refresh — stamped at most
     * hourly, by its statement alone (`UserRepository.stampLastSeen`), never by a save. Null until its first.
     */
    @Column(name = "last_seen_at", insertable = false, updatable = false)
    val lastSeenAt: Instant? = null,
    /**
     * Whether a platform admin disabled the account: then only a platform admin enables it again — a manager of the
     * person's organization may not undo the platform's decision. Written with the account's state, by `UserRepository.disable`
     * and `enable` alone, never by a save.
     */
    @Column(name = "disabled_by_platform", nullable = false, insertable = false, updatable = false)
    val disabledByPlatform: Boolean = false,
) : BaseEntity()
