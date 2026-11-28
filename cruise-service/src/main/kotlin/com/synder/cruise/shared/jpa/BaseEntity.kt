package com.synder.cruise.shared.jpa

import jakarta.persistence.Column
import jakarta.persistence.EntityListeners
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.MappedSuperclass
import java.time.Instant
import java.util.UUID
import org.springframework.data.annotation.CreatedDate
import org.springframework.data.annotation.LastModifiedDate
import org.springframework.data.jpa.domain.support.AuditingEntityListener

@MappedSuperclass
@EntityListeners(AuditingEntityListener::class)
abstract class BaseEntity(
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(updatable = false, nullable = false)
    override val id: UUID? = null,
    @CreatedDate
    @Column(nullable = false, updatable = false)
    override var createdAt: Instant? = null,
    @LastModifiedDate
    @Column(nullable = false)
    override var updatedAt: Instant? = null,
) : Identifiable,
    Auditable
