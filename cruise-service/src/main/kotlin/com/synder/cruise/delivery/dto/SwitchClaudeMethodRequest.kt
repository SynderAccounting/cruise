package com.synder.cruise.delivery.dto

/** AI Engine API's switch: the method the organization's projects run Claude by, `SUBSCRIPTION` or `API_KEY`. */
data class SwitchClaudeMethodRequest(
    val method: String = "",
)
