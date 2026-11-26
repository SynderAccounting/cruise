package com.synder.cruise.notifications

/** How the catalog groups its events, in this order on the Notifications page. */
enum class EventGroup(
    val title: String,
) {
    PHASES("Phases"),
    ANALYSIS("Analysis"),
    PULL_REQUESTS("Pull requests"),
    QA("QA"),
    BUG_FIXES("Bug fixes"),
    DONE("Done"),
    LINKS("Intake and links"),
    SECURITY("Security"),
}
