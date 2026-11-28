package com.synder.cruise.delivery.repository

import com.synder.cruise.delivery.domain.DeliveryRepo
import java.util.UUID
import org.springframework.data.jpa.repository.JpaRepository

interface DeliveryRepoRepository : JpaRepository<DeliveryRepo, UUID> {
    fun findByName(name: String): DeliveryRepo?
}
