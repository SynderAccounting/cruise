package com.synder.cruise.settings.service

/**
 * A key the platform admin panel does not set: one the catalog does not know, or whose home is an organization's
 * or a project's level — those are their MANAGERs'. A bad request (400), answered with [CODE] by the panel's controller.
 */
class NotAServerSetting(
    key: String,
) : IllegalArgumentException("'${key.take(100)}' is not a server setting: an organization's settings are its managers'") {
    companion object {
        const val CODE = "NOT_A_SERVER_SETTING"
    }
}
