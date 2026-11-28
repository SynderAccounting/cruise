package com.synder.cruise.security.dto

/**
 * The new-organization wizard's request: the organization's name and website, and its first project. Every field
 * may be left out here, so a missing one is refused with a sentence that names it, as a wrong one is.
 */
data class CreateOrganizationRequest(
    val name: String? = null,
    /** Empty or left out: none. */
    val website: String? = null,
    val project: NewOrganizationProject? = null,
)
