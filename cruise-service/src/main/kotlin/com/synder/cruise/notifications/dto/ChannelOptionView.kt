package com.synder.cruise.notifications.dto

data class ChannelOptionView(
    val name: String,
    val label: String,
    val values: List<LabelledValue>,
)
