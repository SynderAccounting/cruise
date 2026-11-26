package com.synder.cruise.security.domain

import com.synder.cruise.shared.jpa.BaseEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Table

@Entity
@Table(name = "roles")
class Role(
    @Column(nullable = false, unique = true, length = 50)
    val name: String,
    @Column(length = 255)
    val description: String? = null,
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    val scope: RoleScope = RoleScope.PROJECT,
) : BaseEntity()
