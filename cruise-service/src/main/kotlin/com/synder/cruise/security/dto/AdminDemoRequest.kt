package com.synder.cruise.security.dto

/** Makes an account a demo account ([com.synder.cruise.security.domain.Roles.DEMO]), or takes the role away. */
data class AdminDemoRequest(
    val demo: Boolean? = null,
)
