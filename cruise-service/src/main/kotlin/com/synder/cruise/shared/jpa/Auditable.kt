package com.synder.cruise.shared.jpa

import java.time.Instant

interface Auditable {
    val createdAt: Instant?
    val updatedAt: Instant?
}
