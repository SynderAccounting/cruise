package com.synder.cruise.security.dto

/**
 * One integration of the catalog (`GET /api/admin/integrations`): its name, its card on Organization settings → Connections,
 * the settings keys it owns, whether the platform may restrict it and whether it does now.
 */
data class AdminIntegration(
    val id: String,
    val title: String,
    /** Its card's id on Organization settings → Connections. */
    val section: String,
    val keys: List<String>,
    /** Its source connector's setting, when it has one. */
    val connector: String?,
    val restrictable: Boolean,
    val restricted: Boolean,
    /**
     * The organizations that saved one of its credentials or addresses — a non-empty row of a key of it but its connector's
     * section, which a new organization may start with — each allowed it or not, by name: those not allowed lose it the
     * moment the platform restricts it. Empty for one the platform never restricts.
     */
    val organizationsWithSettings: List<AdminIntegrationOrganization>,
)
