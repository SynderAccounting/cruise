package com.synder.cruise.settings.dto

/**
 * Where the value a page shows comes from: a row on one of the three levels, or none — the default in the code applies. A
 * value a task keeps may also be the task's own ([TASK]): set for that task alone, on its Settings tab — no settings page
 * shows one.
 */
enum class SettingSource {
    PROJECT,
    ORG,
    PLATFORM,
    DEFAULT,
    TASK,
}
