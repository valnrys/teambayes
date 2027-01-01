package io.github.valnrys.teambayes.data

import io.github.valnrys.teambayes.data.db.AppearanceEntity
import io.github.valnrys.teambayes.data.db.GameEntity
import io.github.valnrys.teambayes.data.db.GameWithAppearances
import io.github.valnrys.teambayes.data.db.PlayerEntity
import io.github.valnrys.teambayes.engine.Outcome

// Plain functions between database rows and the app's own types. Nothing here touches
// Android, so they are covered by ordinary JVM tests.

/** The text stored in `games.status`. */
internal object GameStatus {
    const val PENDING = "pending"
    const val FINAL = "final"
}

internal fun PlayerEntity.toStoredPlayer() =
    StoredPlayer(id = id, name = name, active = active, startingMu = startingMu, createdAt = createdAt)

/** The text stored in `games.winner`. */
internal fun Outcome.toCode(): String = when (this) {
    Outcome.A_WINS -> "a"
    Outcome.B_WINS -> "b"
    Outcome.DRAW -> "draw"
}

internal fun outcomeFromCode(code: String): Outcome = when (code) {
    "a" -> Outcome.A_WINS
    "b" -> Outcome.B_WINS
    "draw" -> Outcome.DRAW
    else -> error("Unknown winner code '$code' in the database")
}

// The codes below are written to the database and to backup files, so they are spelled out
// here and must never follow the Kotlin names: renaming a constant must not change what
// is stored. CodeStringsTest pins every string.

/** The text stored in `games.selection` (and a backup file's `selection`). */
internal fun Selection.toCode(): String = when (this) {
    Selection.GENERATED -> "generated"
    Selection.EDITED -> "edited"
    Selection.MANUAL -> "manual"
    Selection.UNKNOWN -> "unknown"
}

internal fun selectionFromCode(code: String): Selection =
    Selection.entries.firstOrNull { it.toCode() == code }
        ?: error("Unknown selection code '$code' in the database")

/** The text stored in `games.source` (and a backup file's `source`). */
internal fun GameSource.toCode(): String = when (this) {
    GameSource.APP -> "app"
    GameSource.IMPORT -> "import"
}

internal fun sourceFromCode(code: String): GameSource =
    GameSource.entries.firstOrNull { it.toCode() == code }
        ?: error("Unknown source code '$code' in the database")

/** The text stored in `appearances.team`. */
internal fun Team.toCode(): String = when (this) {
    Team.A -> "a"
    Team.B -> "b"
}

private fun teamFromCode(code: String): Team =
    Team.entries.firstOrNull { it.toCode() == code } ?: error("Unknown team code '$code' in the database")

/** Splits a game's appearances by team, in a steady order (by player id). */
private fun GameWithAppearances.appearancesOf(team: Team): List<AppearanceEntity> =
    appearances.filter { teamFromCode(it.team) == team }.sortedBy { it.playerId }

/** @throws IllegalStateException if the row is not a pending game. */
internal fun GameWithAppearances.toPendingGame(): PendingGame {
    check(game.status == GameStatus.PENDING) { "Game ${game.id} is not pending" }
    val override = if (game.scoreA != null && game.scoreB != null) Score(game.scoreA, game.scoreB) else null
    return PendingGame(
        id = game.id,
        playedAt = game.playedAt,
        createdAt = game.createdAt,
        selection = selectionFromCode(game.selection),
        teamA = appearancesOf(Team.A).map { PlayerGoals(it.playerId, it.goals) },
        teamB = appearancesOf(Team.B).map { PlayerGoals(it.playerId, it.goals) },
        scoreOverride = override,
    )
}

/**
 * A final game's score: `null` if neither side was recorded (an imported game).
 *
 * @throws IllegalStateException if only one side is, which nothing ever writes.
 */
private fun GameEntity.finalScore(): Score? = when {
    scoreA != null && scoreB != null -> Score(scoreA, scoreB)
    scoreA == null && scoreB == null -> null
    else -> error("Final game $id has only half a score")
}

/** @throws IllegalStateException if the row is not a finalised game. */
internal fun GameWithAppearances.toFinalGame(): FinalGame {
    check(game.status == GameStatus.FINAL) { "Game ${game.id} is not final" }
    return FinalGame(
        id = game.id,
        playedAt = game.playedAt,
        createdAt = game.createdAt,
        selection = selectionFromCode(game.selection),
        source = sourceFromCode(game.source),
        outcome = outcomeFromCode(checkNotNull(game.winner) { "Final game ${game.id} has no winner" }),
        score = game.finalScore(),
        teamA = appearancesOf(Team.A).map { PlayerGoals(it.playerId, it.goals) },
        teamB = appearancesOf(Team.B).map { PlayerGoals(it.playerId, it.goals) },
    )
}

/** The row for [this] final game exactly as it is, id, times and all, for a restore. */
internal fun FinalGame.toEntity() = GameEntity(
    id = id,
    playedAt = playedAt,
    status = GameStatus.FINAL,
    pendingSlot = null,
    winner = outcome.toCode(),
    scoreA = score?.a,
    scoreB = score?.b,
    selection = selection.toCode(),
    createdAt = createdAt,
    source = source.toCode(),
)

/** [this] final game's appearances, as rows. */
internal fun FinalGame.toAppearanceEntities(): List<AppearanceEntity> =
    teamA.map { AppearanceEntity(id, it.playerId, Team.A.toCode(), it.goals) } +
        teamB.map { AppearanceEntity(id, it.playerId, Team.B.toCode(), it.goals) }

internal fun StoredPlayer.toEntity() =
    PlayerEntity(id = id, name = name, active = active, startingMu = startingMu, createdAt = createdAt)

internal fun newGameRow(
    id: String,
    playedAt: Long,
    selection: Selection,
    createdAt: Long,
) = GameEntity(
    id = id,
    playedAt = playedAt,
    status = GameStatus.PENDING,
    pendingSlot = GameEntity.PENDING_SLOT,
    winner = null,
    scoreA = null,
    scoreB = null,
    selection = selection.toCode(),
    createdAt = createdAt,
    source = GameSource.APP.toCode(),
)
