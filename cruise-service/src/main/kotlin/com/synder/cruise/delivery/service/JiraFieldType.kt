package com.synder.cruise.delivery.service

enum class JiraFieldType {
    TEXT,
    NUMBER,
    SELECT,
    REPOS,
    ;

    companion object {
        fun from(raw: String?): JiraFieldType =
            when (raw?.lowercase()) {
                "number" -> NUMBER
                "select" -> SELECT
                "repos", "multiselect" -> REPOS
                else -> TEXT
            }
    }
}
