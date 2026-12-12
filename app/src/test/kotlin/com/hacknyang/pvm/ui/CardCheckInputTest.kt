package com.hacknyang.pvm.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CardCheckInputTest {
    private val card = listOf("1111", "2222", "3333", "4444")

    private fun CardCheckInput.type(digits: String) = digits.forEach(::digit)

    @Test
    fun rightGroupsMoveOnAndFinish() {
        val input = CardCheckInput(card, card.indices.toList())
        input.type("1111")
        assertEquals(CardCheckInput.State.RIGHT, input.state(0))
        assertEquals(1, input.current)
        input.type("222233334444")
        assertTrue(input.allRight)
    }

    @Test
    fun wrongGroupStaysAndStartsOverWithTheNextDigit() {
        val input = CardCheckInput(card, card.indices.toList())
        input.type("1112")
        assertEquals(CardCheckInput.State.WRONG, input.state(0))
        assertEquals(0, input.current)
        assertEquals(listOf(0), input.wrong)
        assertEquals("1111", input.answer(0))
        input.type("1111")
        assertEquals(CardCheckInput.State.RIGHT, input.state(0))
        assertEquals(1, input.current)
    }

    @Test
    fun answerIsOnlyGivenForWrongGroups() {
        val input = CardCheckInput(card, card.indices.toList())
        assertNull(input.answer(0))
        input.type("111")
        assertNull(input.answer(0))
        input.type("1")
        assertNull(input.answer(0))
    }

    @Test
    fun partialCheckAsksOnlyTheChosenGroups() {
        val input = CardCheckInput(card, listOf(1, 3))
        assertEquals(1, input.current)
        input.type("2222")
        assertEquals(3, input.current)
        assertFalse(input.allRight)
        input.type("4444")
        assertTrue(input.allRight)
        assertEquals("", input.groups[0])
    }

    @Test
    fun tappingAGroupClearsItForRetyping() {
        val input = CardCheckInput(card, card.indices.toList())
        input.type("11112222")
        input.select(0)
        assertEquals(0, input.current)
        assertEquals(CardCheckInput.State.EMPTY, input.state(0))
        input.type("1111")
        // Group 2 is already right, so typing skips to group 3.
        assertEquals(2, input.current)
    }
}
