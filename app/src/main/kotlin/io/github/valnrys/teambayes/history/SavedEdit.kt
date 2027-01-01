package io.github.valnrys.teambayes.history

import androidx.lifecycle.SavedStateHandle
import io.github.valnrys.teambayes.engine.Outcome
import java.time.LocalDate

/**
 * Keeps an edit in progress across process death.
 *
 * Android may kill the app while it's in the background and bring it back later. A
 * [SavedStateHandle] survives that, but only holds plain values (strings, numbers, lists
 * of them), so each part of a [GameDraft] is written under its own key: the game id, the
 * day as a day number, the two sides, the goals as two matching lists (ids, counts), and
 * any winner held apart from the score (by its enum name).
 * Names are never saved; they're read from storage again.
 *
 * "Which game is open" is the game id: while it's absent, no edit is open.
 */
internal object SavedEdit {
    const val KEY_GAME_ID = "history.gameId"
    private const val KEY_DAY = "history.day"
    private const val KEY_TEAM_A = "history.teamA"
    private const val KEY_TEAM_B = "history.teamB"
    private const val KEY_GOAL_IDS = "history.goalIds"
    private const val KEY_GOAL_COUNTS = "history.goalCounts"
    private const val KEY_ADJUSTED = "history.adjusted"
    private const val KEY_TYPED_A = "history.typedA"
    private const val KEY_TYPED_B = "history.typedB"
    private const val KEY_PLAYED_AT = "history.playedAt"
    private const val KEY_KEPT_WINNER = "history.keptWinner"
    private const val KEY_UNRECORDED_WINNER = "history.unrecordedWinner"

    /** Writes every part of [draft], replacing what was there. */
    fun writeTo(handle: SavedStateHandle, draft: GameDraft) {
        handle[KEY_GAME_ID] = draft.gameId
        handle[KEY_DAY] = draft.date.toEpochDay()
        handle[KEY_TEAM_A] = ArrayList(draft.teamA)
        handle[KEY_TEAM_B] = ArrayList(draft.teamB)
        handle[KEY_GOAL_IDS] = ArrayList(draft.goals.keys)
        handle[KEY_GOAL_COUNTS] = ArrayList(draft.goals.values)
        handle[KEY_ADJUSTED] = draft.adjusted
        handle[KEY_TYPED_A] = draft.typedA
        handle[KEY_TYPED_B] = draft.typedB
        handle[KEY_PLAYED_AT] = draft.playedAt
        handle[KEY_KEPT_WINNER] = draft.keptWinner?.name
        handle[KEY_UNRECORDED_WINNER] = draft.unrecordedWinner?.name
    }

    /** The draft saved in [handle], or `null` if no edit was open or anything is missing. */
    fun readFrom(handle: SavedStateHandle): GameDraft? {
        val gameId = handle.get<String>(KEY_GAME_ID) ?: return null
        val day = handle.get<Long>(KEY_DAY) ?: return null
        val goalIds = handle.get<ArrayList<String>>(KEY_GOAL_IDS).orEmpty()
        val goalCounts = handle.get<ArrayList<Int>>(KEY_GOAL_COUNTS).orEmpty()
        return GameDraft(
            gameId = gameId,
            date = LocalDate.ofEpochDay(day),
            teamA = handle.get<ArrayList<String>>(KEY_TEAM_A) ?: return null,
            teamB = handle.get<ArrayList<String>>(KEY_TEAM_B) ?: return null,
            goals = goalIds.zip(goalCounts).toMap(),
            adjusted = handle.get<Boolean>(KEY_ADJUSTED) ?: false,
            typedA = handle.get<String>(KEY_TYPED_A).orEmpty(),
            typedB = handle.get<String>(KEY_TYPED_B).orEmpty(),
            playedAt = handle.get<Long>(KEY_PLAYED_AT),
            keptWinner = outcomeNamed(handle.get<String>(KEY_KEPT_WINNER)),
            unrecordedWinner = outcomeNamed(handle.get<String>(KEY_UNRECORDED_WINNER)),
        )
    }

    private fun outcomeNamed(name: String?): Outcome? = name?.let { Outcome.entries.firstOrNull { it.name == name } }
}
