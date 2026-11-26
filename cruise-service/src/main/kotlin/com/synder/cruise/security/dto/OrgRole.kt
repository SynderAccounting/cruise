package com.synder.cruise.security.dto

/** What a person is in their organization: a MANAGER runs it (the MANAGER role on the membership); a MEMBER does not. */
enum class OrgRole {
    MEMBER,
    MANAGER,
}
