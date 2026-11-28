package com.synder.cruise.delivery.service

/** How the pipeline list is ordered. The default is what the list has always been: newest first. */
data class DeliveryTaskSort(
    val key: DeliverySortKey = DeliverySortKey.CREATED,
    val ascending: Boolean = false,
)
