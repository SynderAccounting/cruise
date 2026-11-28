package com.synder.cruise.settings.domain

/** Where a setting lives: the platform (the server), an organization (its connections) or one project. */
enum class SettingLevel {
    PLATFORM,
    ORG,
    PROJECT,
}
