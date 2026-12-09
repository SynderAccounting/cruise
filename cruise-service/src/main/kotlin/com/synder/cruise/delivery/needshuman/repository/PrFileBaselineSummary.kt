package com.synder.cruise.delivery.needshuman.repository

import com.synder.cruise.delivery.needshuman.domain.BaselineMoment
import java.time.Instant
import java.util.UUID

/** A pull request's baseline without its files: what every look of the growth guard reads. */
interface PrFileBaselineSummary {
    val id: UUID
    val fileCount: Int
    val takenWhen: BaselineMoment
    val createdAt: Instant
}
