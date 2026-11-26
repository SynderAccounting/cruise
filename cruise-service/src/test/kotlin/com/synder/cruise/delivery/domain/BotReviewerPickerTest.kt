package com.synder.cruise.delivery.domain

import kotlin.random.Random
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class BotReviewerPickerTest {
    @Test
    fun `leaves out the excluded logins whatever their case or at sign`() {
        val order = BotReviewerPicker.order(listOf("helper-bot", "@Review-bot-one", "cruise-bot"), listOf("@CRUISE-BOT", "review-bot-one"), Random(1))

        assertThat(order).containsExactly("helper-bot")
    }

    @Test
    fun `drops blanks, at signs and repeats`() {
        val order = BotReviewerPicker.order(listOf(" @review-bot-two ", "", "REVIEW-BOT-TWO", "review-bot-one"), emptyList(), Random(1))

        assertThat(order).containsExactlyInAnyOrder("review-bot-two", "review-bot-one")
    }

    @Test
    fun `the same seed gives the same order and every bot is in it`() {
        val pool = listOf("a", "b", "c", "d", "e")

        val first = BotReviewerPicker.order(pool, emptyList(), Random(42))
        val again = BotReviewerPicker.order(pool, emptyList(), Random(42))

        assertThat(first).isEqualTo(again).containsExactlyInAnyOrderElementsOf(pool)
    }

    @Test
    fun `an empty pool gives nobody`() {
        assertThat(BotReviewerPicker.order(emptyList(), listOf("x"), Random(1))).isEmpty()
    }
}
