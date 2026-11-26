package com.synder.cruise.security.dto

/** What a signed-in person in no organization sees (`/welcome`). */
enum class Onboarding {
    /** Their address is not confirmed: "Confirm your email". */
    VERIFY_EMAIL,

    /** Their confirmed address has an open invitation, whatever the sign-up mode: "You're invited to …". */
    INVITED,

    /** The sign-up mode is OPEN and they created fewer organizations than the limit: they create one. */
    CREATE_ORGANIZATION,

    /**
     * No invitation is open, and the sign-up mode is INVITE_ONLY — or OPEN, but they created as many organizations as the
     * limit: they wait for one to their address.
     */
    WAIT_FOR_INVITATION,

    /** The sign-up mode is CLOSED: Cruise is not open for new organizations. */
    SIGNUPS_CLOSED,
}
