package dev.hermeskotlin.core.chat

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A stored reply's numbers, taken from what the gateway's turn-stats plugin kept of its turn. */
class TurnStatTest {

    private val turn = TurnStat(endedAt = 1000.0, input = 900, output = 240, reasoning = 30, calls = 3, seconds = 12.5)

    @Test
    fun theReplyTakesTheTurnThatEndedWhenItDid() {
        val reply = ChatMessage.Assistant(key = "a", text = "Done.", timestamp = 1001.5)
        val annotated = assertIs<ChatMessage.Assistant>(reply.withTurnStat(listOf(turn)))
        assertEquals(TurnUsage(input = 900, output = 240, reasoning = 30, calls = 3), annotated.usage)
        assertEquals(12.5, annotated.seconds)
        // The turn's whole length is what its speed is counted over, tool calls included.
        assertEquals(12.5, annotated.generationSeconds)
    }

    @Test
    fun aTurnThatEndedTooFarAwayIsAnotherTurns() {
        val reply = ChatMessage.Assistant(key = "a", text = "Done.", timestamp = 1000.0 + TURN_STAT_SLACK_SECONDS + 1)
        assertEquals(reply, reply.withTurnStat(listOf(turn)))
        assertEquals(turn, listOf(turn).at(1003.0))
        assertNull(listOf(turn).at(1010.0))
    }

    @Test
    fun aTurnWithoutItsNumbersLeavesThemOut() {
        val unsettled = turn.copy(settled = false)
        assertNull(unsettled.usage)
        val reply = ChatMessage.Assistant(key = "a", text = "Done.", timestamp = 1000.0)
        val annotated = assertIs<ChatMessage.Assistant>(reply.withTurnStat(listOf(unsettled)))
        assertNull(annotated.usage)
        // Its length is still worth showing.
        assertEquals(12.5, annotated.seconds)
    }

    @Test
    fun aReplyAlreadyCountedKeepsWhatItHas() {
        val counted = ChatMessage.Assistant(
            key = "a", text = "Done.", timestamp = 1000.0,
            usage = TurnUsage(input = 10, output = 5, reasoning = 0, calls = 1), seconds = 2.0, generationSeconds = 1.5,
        )
        val annotated = assertIs<ChatMessage.Assistant>(counted.withTurnStat(listOf(turn)))
        assertEquals(TurnUsage(input = 10, output = 5, reasoning = 0, calls = 1), annotated.usage)
        assertEquals(2.0, annotated.seconds)
    }

    @Test
    fun aPromptOrANoticeIsLeftAlone() {
        val prompt = ChatMessage.User("u", "hi", timestamp = 1000.0)
        assertTrue(prompt.withTurnStat(listOf(turn)) === prompt)
        assertTrue(ChatMessage.Assistant(key = "a", text = "Done.").withTurnStat(listOf(turn)).let { it is ChatMessage.Assistant && it.usage == null })
    }
}
