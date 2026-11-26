package com.synder.cruise.sources.collector.repository

import com.synder.cruise.sources.collector.domain.SnapshotReadingChoice
import java.util.UUID
import org.springframework.data.jpa.repository.JpaRepository

interface SnapshotReadingChoiceRepository : JpaRepository<SnapshotReadingChoice, UUID>
