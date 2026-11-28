package com.synder.cruise.delivery.prompts.dto

/** One prompt key as a level's settings show it: `GET /api/prompts?level=`. */
data class PromptTemplateView(
    val key: String,
    val title: String,
    val description: String,
    val placeholders: List<PromptPlaceholderView>,
    val effective: EffectivePromptView,
    val own: OwnPromptView?,
    val builtin: String,
    val differsFromBuiltin: Boolean,
    val canEdit: Boolean,
)
