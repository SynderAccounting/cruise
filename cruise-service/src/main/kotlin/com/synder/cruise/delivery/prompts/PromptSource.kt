package com.synder.cruise.delivery.prompts

import com.synder.cruise.delivery.prompts.domain.TaskPromptRow

/**
 * Where the template a prompt was rendered with came from: the code, the organization's, the project's own — or a text
 * written for one task alone ([TASK]: a row of [TaskPromptRow], kept by the task's settings snapshot).
 */
enum class PromptSource { BUILTIN, ORG, PROJECT, TASK }
