package com.synder.cruise.shared.crypto.service

/**
 * A stored secret that does not open: not in the v2 format, the wrong key, or text that was altered or cut short. The
 * message names where the value is stored — a setting's key and its organization and project, or a user and a project —
 * and why, never the value.
 */
class StoredSecretUnreadable(
    where: String,
    reason: String,
) : RuntimeException("Cannot decrypt $where: $reason")
