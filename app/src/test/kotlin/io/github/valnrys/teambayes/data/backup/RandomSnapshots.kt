package io.github.valnrys.teambayes.data.backup

import io.github.valnrys.teambayes.data.FinalGame
import io.github.valnrys.teambayes.data.GameSource
import io.github.valnrys.teambayes.data.PlayerGoals
import io.github.valnrys.teambayes.data.Score
import io.github.valnrys.teambayes.data.Selection
import io.github.valnrys.teambayes.data.Snapshot
import io.github.valnrys.teambayes.data.StoredPlayer
import io.github.valnrys.teambayes.data.normaliseName
import io.github.valnrys.teambayes.data.replayOrder
import io.github.valnrys.teambayes.engine.Outcome
import kotlin.random.Random

/** Pieces of odd names: accents (precomposed and combining), astral letters, emoji, scripts. */
private val namePieces = listOf(
    "Ottoline", "Bramwell", "Zoë", "E\u0301mile", "Émile", "🦊", "𝔘𝔫𝔦", "Łukasz", "İlkay", "ß", "Σίσυφος",
    "李小龍", "Ñandú", "O'Brien", "van der Berg", "a\u0308\u0301", "👩‍👩‍👧", "\u00a0Pad\u2003", "Dž", "ǅ",
    "\"Quote\"", "Back\\slash", "Tab\there", "x",
)

private const val ID_CHARS = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789_-"

/** Builds valid snapshots (every rule the reader checks holds) in a random order. */
internal class RandomSnapshots(seed: Int) {
    private val random = Random(seed)
    // No earliest time is checked; 1900 stands for a game dated far back in the date picker.
    private val earliest = java.time.Instant.parse("1900-01-01T12:00:00Z").toEpochMilli()
    private val latest = NOW.toEpochMilli() + FUTURE_SLACK_MS

    fun snapshot(maxPlayers: Int = 30, maxGames: Int = 40): Snapshot {
        val ids = HashSet<String>()
        val names = HashSet<String>()
        val players = List(random.nextInt(1, maxPlayers + 1)) {
            val id = freshId(ids)
            val name = freshName(names)
            StoredPlayer(id = id, name = name, active = random.nextInt(4) != 0, startingMu = mu(), createdAt = time())
        }
        val gameIds = HashSet<String>()
        val games = if (players.size < 2) emptyList() else buildList {
            repeat(random.nextInt(0, maxGames + 1)) {
                val game = game(freshId(gameIds), players)
                add(game)
                // Sometimes a second game the same day, entered 1 ms later.
                if (random.nextInt(5) == 0) add(game(freshId(gameIds), players, game.playedAt, game.createdAt + 1))
            }
        }
        return Snapshot(players.shuffled(random), games.shuffled(random))
    }

    private fun game(id: String, players: List<StoredPlayer>, playedAt: Long = time(), createdAt: Long = time()): FinalGame {
        val pool = players.shuffled(random)
        val total = random.nextInt(2, minOf(pool.size, MAX_PLAYERS_PER_GAME) + 1)
        val bibsCount = random.nextInt(1, total) // uneven teams as often as not
        fun side(from: List<StoredPlayer>) = from.map { PlayerGoals(it.id, if (random.nextBoolean()) 0 else random.nextInt(0, MAX_GOALS + 1)) }
        // A file may hold any winner with no score, but with a score the winner follows it.
        val score = if (random.nextInt(3) == 0) null else Score(random.nextInt(0, 100), random.nextInt(0, 100))
        return FinalGame(
            id = id,
            playedAt = playedAt.coerceAtMost(latest),
            createdAt = createdAt.coerceAtMost(latest),
            selection = Selection.entries.random(random),
            source = GameSource.entries.random(random),
            outcome = score?.let(::winnerOf) ?: Outcome.entries.random(random),
            score = score,
            teamA = side(pool.subList(0, bibsCount)),
            teamB = side(pool.subList(bibsCount, total)),
        )
    }

    private fun freshId(taken: MutableSet<String>): String {
        while (true) {
            val id = when (random.nextInt(3)) {
                0 -> java.util.UUID(random.nextLong(), random.nextLong()).toString()
                else -> String(CharArray(random.nextInt(1, MAX_ID_LENGTH + 1)) { ID_CHARS[random.nextInt(ID_CHARS.length)] })
            }
            if (taken.add(id)) return id
        }
    }

    private fun freshName(taken: MutableSet<String>): String {
        while (true) {
            val raw = List(random.nextInt(1, 4)) { namePieces.random(random) }.joinToString(if (random.nextBoolean()) " " else "  ")
            val name = normaliseName(raw)
            if (name.isEmpty() || name.length > 60 || name.any { Character.isISOControl(it) }) continue
            if (taken.add(name.lowercase())) return name
        }
    }

    private fun mu(): Double = when (random.nextInt(8)) {
        0 -> 25.0
        1 -> 0.0
        2 -> 50.0
        3 -> -0.0
        4 -> Double.fromBits(random.nextLong(0L, 50.0.toRawBits() + 1)) // any bit pattern from 0 to 50
        else -> random.nextDouble(0.0, 50.0)
    }

    private fun time(): Long = when (random.nextInt(6)) {
        0 -> earliest
        1 -> latest
        else -> random.nextLong(earliest, latest + 1)
    }
}

/** [snapshot] in the order the reader gives back: players by creation then id, games in replay order, sides by id. */
internal fun canonical(snapshot: Snapshot) = Snapshot(
    players = snapshot.players.sortedWith(compareBy({ it.createdAt }, { it.id })),
    games = snapshot.games.sortedWith(replayOrder).map { game ->
        game.copy(teamA = game.teamA.sortedBy { it.playerId }, teamB = game.teamB.sortedBy { it.playerId })
    },
)

/** Who [score] says won, as the app decides it. */
internal fun winnerOf(score: Score): Outcome = when {
    score.a > score.b -> Outcome.A_WINS
    score.b > score.a -> Outcome.B_WINS
    else -> Outcome.DRAW
}
