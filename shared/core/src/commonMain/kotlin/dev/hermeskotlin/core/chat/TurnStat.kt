package dev.hermeskotlin.core.chat

/**
 * One finished turn as the gateway's turn-stats plugin kept it: the counters the chat had gained by its
 * end, and how long it ran. The plugin settles a turn with the next turn's snapshot (or the counters as
 * they stand for the newest), so a turn it couldn't settle yet says so and its numbers are zero.
 */
data class TurnStat(
    /** When the turn ended, on the gateway's clock (epoch seconds): the reply's own time is close to it. */
    val endedAt: Double,
    val input: Long,
    val output: Long,
    val reasoning: Long,
    val calls: Long,
    /** Its start to its end, in seconds: the whole turn, tool calls included. */
    val seconds: Double,
    val settled: Boolean = true,
) {
    val usage: TurnUsage? get() = TurnUsage(input, output, reasoning, calls).takeIf { it.any && settled }
}

/** The turn that ended at [endedAt], from [stats]: none when the nearest is further than [slack] seconds away. */
fun List<TurnStat>.at(endedAt: Double, slack: Double = TURN_STAT_SLACK_SECONDS): TurnStat? =
    minByOrNull { kotlin.math.abs(it.endedAt - endedAt) }?.takeIf { kotlin.math.abs(it.endedAt - endedAt) <= slack }

/**
 * How near a reply's stored time and a turn's end have to be to be the same turn: the two clocks are the
 * gateway's both, but the reply row's time is a second or two after the event that closed the turn.
 */
const val TURN_STAT_SLACK_SECONDS = 5.0
