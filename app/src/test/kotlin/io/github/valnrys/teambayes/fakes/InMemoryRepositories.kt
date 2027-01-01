package io.github.valnrys.teambayes.fakes

import io.github.valnrys.teambayes.data.BackupRepository
import io.github.valnrys.teambayes.data.DuplicateNameException
import io.github.valnrys.teambayes.data.FinalGame
import io.github.valnrys.teambayes.data.FinalGameEdit
import io.github.valnrys.teambayes.data.GameRepository
import io.github.valnrys.teambayes.data.GameSource
import io.github.valnrys.teambayes.data.NoPendingGameException
import io.github.valnrys.teambayes.data.NoSuchGameException
import io.github.valnrys.teambayes.data.NoSuchPlayerException
import io.github.valnrys.teambayes.data.PendingGame
import io.github.valnrys.teambayes.data.PendingGameBlocksRestoreException
import io.github.valnrys.teambayes.data.PendingGameExistsException
import io.github.valnrys.teambayes.data.PlayerGoals
import io.github.valnrys.teambayes.data.PlayerHasGamesException
import io.github.valnrys.teambayes.data.PlayerRepository
import io.github.valnrys.teambayes.data.Score
import io.github.valnrys.teambayes.data.Selection
import io.github.valnrys.teambayes.data.Snapshot
import io.github.valnrys.teambayes.data.StoredPlayer
import io.github.valnrys.teambayes.data.normaliseName
import io.github.valnrys.teambayes.data.requireScoreKept
import io.github.valnrys.teambayes.data.selectionAfterEdit
import io.github.valnrys.teambayes.data.validateEdit
import io.github.valnrys.teambayes.engine.Outcome
import io.github.valnrys.teambayes.engine.Prior
import io.github.valnrys.teambayes.matchday.Player
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.StateFlow

// Repositories that keep everything in memory, so ViewModel tests run on the laptop
// without a database. They follow the real ones' rules where match day relies on them
// (unique names, one pending game) and remember what they were asked to do.

/** A stored, active player with the same id, name and starting mu as [player]. */
fun storedFrom(player: Player, active: Boolean = true) =
    StoredPlayer(id = player.id, name = player.name, active = active, startingMu = player.rating.mu, createdAt = 0)

/**
 * Players in memory.
 *
 * @param initial the players stored at the start.
 * @param reportAddsAtOnce if false, [players] doesn't show an added player until
 *   [reportAdds] is called, like a database whose flow emits a little after the write.
 *   Renames, (de)activations and deletes are always reported at once.
 * @param games where to look for who has played, for [playerIdsInGames] and the
 *   [deletePlayer] guard, as the real repository looks at the appearances table. With
 *   `null`, nobody has played.
 */
class InMemoryPlayerRepository(
    initial: List<StoredPlayer> = emptyList(),
    private val reportAddsAtOnce: Boolean = true,
    private val games: InMemoryGameRepository? = null,
) : PlayerRepository {
    /** What is stored, which [players] may not have reported yet. */
    private var stored = initial.sortedBy { it.name.lowercase() }
    private val reported = MutableStateFlow(stored)

    override val players: StateFlow<List<StoredPlayer>> = reported

    /** Makes [players] catch up with what is stored. */
    fun reportAdds() {
        reported.value = stored
    }

    override val playerIdsInGames: Flow<Set<String>> = games?.playerIdsInGames ?: flowOf(emptySet())

    /** If true, [renamePlayer], [setActive] and [deletePlayer] throw, like a write that fails. */
    var failWrites = false

    /** If set, [renamePlayer], [setActive] and [deletePlayer] wait for it, so a test can act mid-write. */
    var writeGate: CompletableDeferred<Unit>? = null

    /** Each [addPlayer] call's name and starting mu, in order. */
    val added = mutableListOf<Pair<String, Double>>()

    /** If set, [addPlayer] waits for it before saving, so a test can act while a save is running. */
    var gate: CompletableDeferred<Unit>? = null

    private var nextId = 1

    override suspend fun addPlayersInOrder(namesBestToWorst: List<String>) {
        val mus = Prior.fromRankOrder(namesBestToWorst.size)
        namesBestToWorst.zip(mus).forEach { (name, mu) -> addPlayer(name, mu) }
    }

    override suspend fun addPlayer(name: String, startingMu: Double): String {
        gate?.await()
        val clean = normaliseName(name)
        if (stored.any { it.name.equals(clean, ignoreCase = true) }) throw DuplicateNameException(clean)
        val player = StoredPlayer("new-${nextId++}", clean, active = true, startingMu = startingMu, createdAt = 0)
        added += clean to startingMu
        stored = (stored + player).sortedBy { it.name.lowercase() }
        if (reportAddsAtOnce) reportAdds()
        return player.id
    }

    override suspend fun renamePlayer(id: String, newName: String) {
        beforeWrite()
        val clean = normaliseName(newName)
        require(clean.isNotEmpty()) { "A player's name can't be blank" }
        val current = stored.firstOrNull { it.id == id } ?: throw NoSuchPlayerException(id)
        if (current.name == clean) return
        if (stored.any { it.id != id && it.name.lowercase() == clean.lowercase() }) throw DuplicateNameException(clean)
        replaceStored(stored.map { if (it.id == id) it.copy(name = clean) else it })
    }

    override suspend fun setActive(id: String, active: Boolean) {
        beforeWrite()
        if (stored.none { it.id == id }) throw NoSuchPlayerException(id)
        replaceStored(stored.map { if (it.id == id) it.copy(active = active) else it })
    }

    override suspend fun deletePlayer(id: String) {
        beforeWrite()
        if (stored.none { it.id == id }) throw NoSuchPlayerException(id)
        if (games != null && id in games.playerIdsNow()) throw PlayerHasGamesException(id)
        replaceStored(stored.filterNot { it.id == id })
    }

    private suspend fun beforeWrite() {
        writeGate?.await()
        check(!failWrites) { "Write failed" }
    }

    private fun replaceStored(players: List<StoredPlayer>) {
        stored = players.sortedBy { it.name.lowercase() }
        reportAdds()
    }

    /** Every stored player right now, reported or not. For [InMemoryBackupRepository]. */
    fun storedNow(): List<StoredPlayer> = stored

    /** Swaps every player for [players] and reports it at once, as a restore does. */
    fun replaceAllStored(players: List<StoredPlayer>) = replaceStored(players)
}

/**
 * Games in memory, following the real repository's rules: one pending game at a time,
 * goals never negative, and finalising moves the pending game to [finalGames].
 *
 * @param finalGames finished games at the start, for ratings.
 */
class InMemoryGameRepository(finalGames: List<FinalGame> = emptyList()) : GameRepository {

    /** One [savePending] call's arguments. */
    data class SavedPending(val playedAt: Long, val teamA: List<String>, val teamB: List<String>, val selection: Selection)

    /** Each successful [savePending] call, in order. */
    val savedPending = mutableListOf<SavedPending>()

    /** If set, [savePending] waits for it, so a test can act while a save is running. */
    var gate: CompletableDeferred<Unit>? = null

    /** Each successful [finalise] call's winner and score, in order. */
    val finalised = mutableListOf<Triple<Outcome, Int, Int>>()

    /** If true, [finalise] throws, like a write that fails. */
    var failFinalise = false

    /** If true, [setGoals] and [setScoreOverride] throw, like a write that fails. */
    var failRecordWrites = false

    /** How many of the next [setGoals] and [setScoreOverride] calls throw. */
    var failNextRecordWrites = 0

    /** How many of the next reads of [pendingGame] throw, like a read that fails. */
    var failNextReads = 0

    /** If true, [discardPending] throws. */
    var failDiscard = false

    /** If true, [updateFinalGame] and [deleteFinalGame] throw, like a write that fails. */
    var failFinalWrites = false

    /** Each successful [updateFinalGame] call, in order. */
    val updatedFinals = mutableListOf<FinalGameEdit>()

    /** Each successful [deleteFinalGame] call's id, in order. */
    val deletedFinals = mutableListOf<String>()

    /**
     * Player ids the fake treats as existing, for [updateFinalGame]'s "unknown player"
     * check. `null` (the default) accepts any id.
     */
    var knownPlayerIds: Set<String>? = null

    /**
     * If set, [setGoals], [setScoreOverride] and [discardPending] wait for it, so a test
     * can act while one of those writes is still running.
     */
    var writeGate: CompletableDeferred<Unit>? = null

    private val pending = MutableStateFlow<PendingGame?>(null)

    override val pendingGame: Flow<PendingGame?> = flow {
        if (failNextReads > 0) {
            failNextReads--
            error("Read failed")
        }
        emitAll(pending)
    }

    /** The pending game stored right now, for tests to check. */
    val pendingNow: PendingGame? get() = pending.value
    private val finals = MutableStateFlow(finalGames)
    override val finalGames: StateFlow<List<FinalGame>> = finals

    /** Puts [game] in storage as the pending game, as if saved in an earlier session. */
    fun seedPending(game: PendingGame) {
        pending.value = game
    }

    override suspend fun savePending(
        playedAt: Long,
        teamA: List<String>,
        teamB: List<String>,
        selection: Selection,
    ): String {
        gate?.await()
        if (pending.value != null) throw PendingGameExistsException()
        savedPending += SavedPending(playedAt, teamA, teamB, selection)
        val id = "game-${savedPending.size}"
        pending.value = PendingGame(
            id = id,
            playedAt = playedAt,
            createdAt = 0,
            selection = selection,
            teamA = teamA.map { PlayerGoals(it, 0) },
            teamB = teamB.map { PlayerGoals(it, 0) },
            scoreOverride = null,
        )
        return id
    }

    override suspend fun setGoals(playerId: String, goals: Int) {
        writeGate?.await()
        failIfAsked()
        require(goals >= 0)
        val game = pending.value ?: throw NoPendingGameException()
        require(playerId in (game.teamA + game.teamB).map { it.playerId }) { "$playerId is not in the game" }
        fun List<PlayerGoals>.with() = map { if (it.playerId == playerId) it.copy(goals = goals) else it }
        pending.value = game.copy(teamA = game.teamA.with(), teamB = game.teamB.with())
    }

    override suspend fun setScoreOverride(score: Score?) {
        writeGate?.await()
        failIfAsked()
        val game = pending.value ?: throw NoPendingGameException()
        pending.value = game.copy(scoreOverride = score)
    }

    override suspend fun finalise(winner: Outcome, scoreA: Int, scoreB: Int): String {
        check(!failFinalise) { "Finalise failed" }
        val game = pending.value ?: throw NoPendingGameException()
        finalised += Triple(winner, scoreA, scoreB)
        finals.value = finals.value + FinalGame(
            id = game.id,
            playedAt = game.playedAt,
            createdAt = game.createdAt,
            selection = game.selection,
            source = GameSource.APP,
            outcome = winner,
            score = Score(scoreA, scoreB),
            teamA = game.teamA,
            teamB = game.teamB,
        )
        pending.value = null
        return game.id
    }

    private fun failIfAsked() {
        check(!failRecordWrites) { "Write failed" }
        if (failNextRecordWrites > 0) {
            failNextRecordWrites--
            error("Write failed")
        }
    }

    override suspend fun discardPending() {
        writeGate?.await()
        check(!failDiscard) { "Discard failed" }
        pending.value = null
    }

    /** Everyone in the pending game or any final game, like the appearances table. */
    val playerIdsInGames: Flow<Set<String>>
        get() = combine(pending, finals) { game, games -> idsIn(game, games) }

    /** [playerIdsInGames] right now. */
    fun playerIdsNow(): Set<String> = idsIn(pending.value, finals.value)

    private fun idsIn(game: PendingGame?, games: List<FinalGame>): Set<String> =
        (game?.let { it.teamA + it.teamB }.orEmpty() + games.flatMap { it.teamA + it.teamB })
            .map { it.playerId }
            .toSet()

    override suspend fun getFinalGame(id: String): FinalGame? = finals.value.firstOrNull { it.id == id }

    override suspend fun updateFinalGame(edit: FinalGameEdit) {
        writeGate?.await()
        check(!failFinalWrites) { "Write failed" }
        validateEdit(edit)
        knownPlayerIds?.let { known ->
            val unknown = (edit.teamA + edit.teamB).map { it.playerId }.filter { it !in known }
            require(unknown.isEmpty()) { "Unknown player(s): ${unknown.joinToString()}" }
        }
        val existing = finals.value.firstOrNull { it.id == edit.id } ?: throw NoSuchGameException(edit.id)
        requireScoreKept(existing, edit)
        val updated = existing.copy(
            playedAt = edit.playedAt,
            selection = selectionAfterEdit(existing, edit),
            outcome = edit.outcome,
            score = edit.score,
            teamA = edit.teamA.sortedBy { it.playerId },
            teamB = edit.teamB.sortedBy { it.playerId },
        )
        updatedFinals += edit
        // Kept in replay order, as the real repository's query returns them.
        finals.value = finals.value.map { if (it.id == edit.id) updated else it }
            .sortedWith(compareBy({ it.playedAt }, { it.createdAt }, { it.id }))
    }

    override suspend fun deleteFinalGame(id: String) {
        writeGate?.await()
        check(!failFinalWrites) { "Write failed" }
        if (finals.value.none { it.id == id }) throw NoSuchGameException(id)
        deletedFinals += id
        finals.value = finals.value.filterNot { it.id == id }
    }

    /** Swaps every final game for [games], in replay order, as a restore does. */
    fun replaceAllFinals(games: List<FinalGame>) {
        finals.value = games.sortedWith(compareBy({ it.playedAt }, { it.createdAt }, { it.id }))
    }
}

/**
 * Backups in memory, for ViewModel tests.
 *
 * Given [players] and [games], it reads from and writes to them, so screens watching those
 * fakes see a restore land; a pending game there blocks [replaceAll] as the real one does.
 * Without them it keeps its own [current] snapshot.
 *
 * @param initial what [snapshot] returns at the start when not linked to other fakes.
 */
class InMemoryBackupRepository(
    private val players: InMemoryPlayerRepository? = null,
    private val games: InMemoryGameRepository? = null,
    initial: Snapshot = Snapshot(emptyList(), emptyList()),
) : BackupRepository {

    /** What is stored when not linked to other fakes. */
    var current: Snapshot = initial
        private set

    /** If true, [snapshot] throws, like a read that fails. */
    var failSnapshot = false

    /** If true, [replaceAll] throws (after the pending check) and changes nothing, like a failed write. */
    var failReplace = false

    /** If true, [replaceAll] throws [PendingGameBlocksRestoreException] even when not linked to [games]. */
    var pendingGameBlocks = false

    /** If set, [snapshot] and [replaceAll] wait for it, so a test can act mid-operation. */
    var gate: CompletableDeferred<Unit>? = null

    /** Each successful [replaceAll] call's snapshot, in order. */
    val replaced = mutableListOf<Snapshot>()

    /** How many times [snapshot] was called, successful or not. */
    var snapshotCalls = 0
        private set

    override suspend fun snapshot(): Snapshot {
        snapshotCalls++
        gate?.await()
        check(!failSnapshot) { "Read failed" }
        return if (players != null || games != null) {
            Snapshot(players?.storedNow() ?: current.players, games?.finalGames?.value ?: current.games)
        } else {
            current
        }
    }

    override suspend fun replaceAll(snapshot: Snapshot) {
        gate?.await()
        if (pendingGameBlocks || games?.pendingNow != null) throw PendingGameBlocksRestoreException()
        check(!failReplace) { "Write failed" }
        replaced += snapshot
        current = snapshot
        players?.replaceAllStored(snapshot.players)
        games?.replaceAllFinals(snapshot.games)
    }
}
