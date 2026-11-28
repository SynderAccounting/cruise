package com.synder.cruise.delivery.slack

object SlackModalBuilder {
    const val CALLBACK_ID = "cruise_create_task"
    const val BLOCK_TITLE = "title_block"
    const val BLOCK_DESCRIPTION = "description_block"
    const val BLOCK_START = "start_block"
    const val ACTION_TITLE = "title_input"
    const val ACTION_DESCRIPTION = "description_input"
    const val ACTION_START = "start_input"

    fun createTaskView(prefillTitle: String?): Map<String, Any?> =
        mapOf(
            "type" to "modal",
            "callback_id" to CALLBACK_ID,
            "title" to plainText("New Cruise task"),
            "submit" to plainText("Create"),
            "close" to plainText("Cancel"),
            "blocks" to
                listOf(
                    inputBlock(
                        blockId = BLOCK_TITLE,
                        label = "Title",
                        element = textInput(ACTION_TITLE, multiline = false, initial = prefillTitle?.ifBlank { null }),
                    ),
                    inputBlock(
                        blockId = BLOCK_DESCRIPTION,
                        label = "Description — what needs to be done",
                        element = textInput(ACTION_DESCRIPTION, multiline = true, initial = null),
                    ),
                    mapOf(
                        "type" to "actions",
                        "block_id" to BLOCK_START,
                        "elements" to
                            listOf(
                                mapOf(
                                    "type" to "checkboxes",
                                    "action_id" to ACTION_START,
                                    "initial_options" to listOf(startOption()),
                                    "options" to listOf(startOption()),
                                ),
                            ),
                    ),
                ),
        )

    private fun startOption() = mapOf("text" to plainText("Start immediately"), "value" to "start")

    private fun inputBlock(
        blockId: String,
        label: String,
        element: Map<String, Any?>,
    ) = mapOf("type" to "input", "block_id" to blockId, "label" to plainText(label), "element" to element)

    private fun textInput(
        actionId: String,
        multiline: Boolean,
        initial: String?,
    ): Map<String, Any?> =
        buildMap {
            put("type", "plain_text_input")
            put("action_id", actionId)
            put("multiline", multiline)
            if (initial != null) put("initial_value", initial)
        }

    private fun plainText(text: String) = mapOf("type" to "plain_text", "text" to text)
}
