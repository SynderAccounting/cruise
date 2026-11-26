package com.synder.cruise.delivery.dto

import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size

/**
 * A task made in Cruise: no Jira issue behind it. [issueType] picks the phases as a Jira issue's type does
 * (`delivery.phases-by-issue-type`); [devTested] gives it the dev-testing label, which drops the QA phases; [repos] are the
 * project's repositories it works in, the first its primary one — none named, a project with one repository gives it that
 * one, and a task of a project with several waits for them on its card. [start] starts its first phase at once, once it
 * has repositories.
 */
data class CreateCruiseTaskRequest(
    @field:NotBlank(message = "A task needs a title")
    @field:Size(max = 500, message = "A title of 500 characters at most")
    val title: String,
    @field:Size(max = 50_000, message = "A description of 50,000 characters at most")
    val description: String? = null,
    @field:Size(max = 50, message = "A type of 50 characters at most")
    val issueType: String? = null,
    val repos: List<String> = emptyList(),
    val devTested: Boolean = false,
    val start: Boolean = false,
)
