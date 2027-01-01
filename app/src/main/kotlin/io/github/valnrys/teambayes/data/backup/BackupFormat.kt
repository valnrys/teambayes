package io.github.valnrys.teambayes.data.backup

import io.github.valnrys.teambayes.data.Snapshot
import java.time.Instant

// The backup file's fixed names and limits, and what reading one can report. See
// docs/decisions.md ("Backup file format") for the layout.

/** The value of a backup file's `"format"` key. Anything else isn't a backup. */
const val BACKUP_FORMAT = "teambayes-backup"

/** The file format version this app writes, and the newest it can read. */
const val BACKUP_VERSION = 1

/** The largest backup file accepted, in bytes (5 MB), counted while reading. */
const val MAX_BACKUP_BYTES = 5 * 1024 * 1024

/** Most players a file may hold. */
internal const val MAX_BACKUP_PLAYERS = 2_000

/** Most games a file may hold. */
internal const val MAX_BACKUP_GAMES = 50_000

/** Most players in one game, both sides together. */
internal const val MAX_PLAYERS_PER_GAME = 64

/** Most goals one player, or one side's score, may have in a game. */
internal const val MAX_GOALS = 99

/** Longest player or game id. Ids use only `A-Z a-z 0-9 _ -`. */
internal const val MAX_ID_LENGTH = 64

/** Range a player's starting mu must fall in. */
internal const val MIN_STARTING_MU = 0.0
internal const val MAX_STARTING_MU = 50.0

/**
 * How far a time may be past the later of the file's `exportedAt` and the reading phone's
 * "now": a day, for clocks and zones that are a little out. There is no earliest time: a
 * phone whose clock was years out still stores what it stored, and must restore it.
 */
internal const val FUTURE_SLACK_MS = 24L * 60 * 60 * 1000

/** What [BackupCodec.export] made. */
sealed interface ExportResult {
    /** A file to save, already read back as valid; [summary] is what a restore will see. */
    class Ready(val bytes: ByteArray, val summary: BackupSummary) : ExportResult

    /** The phone's data would make a file that can't be restored, for this reason. */
    data class Refused(val problem: BackupProblem) : ExportResult
}

/** What [BackupCodec.decode] found. */
sealed interface DecodeResult {
    /** A valid backup, ready for `BackupRepository.replaceAll`. */
    data class Ok(val snapshot: Snapshot, val summary: BackupSummary) : DecodeResult

    /** Not restorable; [problem] is the first thing wrong, in file order. */
    data class Invalid(val problem: BackupProblem) : DecodeResult
}

/**
 * What a valid backup holds, for the "Replace everything on this phone?" question.
 *
 * @property firstPlayed the earliest game's played time, or `null` if there are no games.
 * @property lastPlayed the latest game's played time, or `null` if there are no games.
 * @property gamesWithoutScore games whose score was never recorded (imported ones).
 */
data class BackupSummary(
    val players: Int,
    val games: Int,
    val firstPlayed: Instant?,
    val lastPlayed: Instant?,
    val exportedAt: Instant,
    val gamesWithoutScore: Int,
)

/**
 * The first thing wrong with a file that can't be restored. Each one maps to one plain
 * sentence on the error dialog. Indexes count from 1, in file order, as a person would.
 */
sealed interface BackupProblem {
    /** Bigger than [MAX_BACKUP_BYTES]. */
    data object TooBig : BackupProblem

    /** Not readable JSON: broken syntax, not UTF-8, nested too deep, or a key repeated. */
    data object NotJson : BackupProblem

    /** JSON, but not a TeamBayes backup: no `"format": "teambayes-backup"`, or no usable version. */
    data object NotABackup : BackupProblem

    /** Made by a newer app, in a format [version] this one can't read. */
    data class NewerVersion(val version: Int) : BackupProblem

    /**
     * A top-level part of the file is missing, wrong, or unexpected: [field] is its key,
     * for example `"players"` (also used when there are more than 2,000 players or
     * 50,000 games) or `"exportedAt"`. Added beside the plan's list for problems outside
     * any one player or game.
     */
    data class BadField(val field: String) : BackupProblem

    /** The players list is empty. */
    data object NoPlayers : BackupProblem

    /** Two players share [name], ignoring case (as the phone compares names). */
    data class DuplicateName(val name: String) : BackupProblem

    /**
     * Player [index] (from 1) has a missing, wrong or unexpected [field]: `"id"`, `"name"`
     * (blank after tidying, longer than 60 characters, or unusable characters),
     * `"active"`, `"startingMu"` (not a number from 0 to 50), `"createdAt"`, `"entry"`
     * (not an object at all), or the name of a key a backup never has.
     */
    data class BadPlayer(val index: Int, val field: String) : BackupProblem

    /**
     * Game [index] (from 1, in file order) is wrong for [reason].
     *
     * @property playedAt the game's played time, if that much could be read, for the
     *   message's date.
     * @property playerName the player concerned, if known (for [GameReason.PLAYER_TWICE]
     *   and [GameReason.BAD_GOALS]).
     * @property field for [GameReason.BAD_FIELD] (and date reasons about `createdAt`): the
     *   key at fault, such as `"source"` or `"bibs"`. Added beside the plan's fields.
     */
    data class BadGame(
        val index: Int,
        val playedAt: Instant?,
        val reason: GameReason,
        val playerName: String? = null,
        val field: String? = null,
    ) : BackupProblem

    /** Two players, or two games, share [id]. */
    data class DuplicateId(val id: String) : BackupProblem
}

/** Why a game in a backup was refused. */
enum class GameReason {
    /** It names a player who isn't in the file's players list. */
    UNKNOWN_PLAYER,

    /** One player is listed twice, on the same side or on both. */
    PLAYER_TWICE,

    /** A side has no players. */
    EMPTY_SIDE,

    /** More than [MAX_PLAYERS_PER_GAME] players. */
    TOO_MANY_PLAYERS,

    /** A player's goals aren't a whole number from 0 to 99. */
    BAD_GOALS,

    /** The score isn't `null` or two whole numbers from 0 to 99. */
    BAD_SCORE,

    /** The winner isn't `bibs`, `nonBibs` or `draw`. */
    BAD_WINNER,

    /**
     * The score says a different result from the winner (a 1–3 marked as a Bibs win). The
     * app never stores one: with a score, the winner follows it.
     */
    SCORE_NOT_WINNER,

    /** The selection isn't `generated`, `edited`, `manual` or `unknown`. */
    BAD_SELECTION,

    /** A time more than a day after both the file's `exportedAt` and the reading phone's now. */
    FUTURE_DATE,

    /** A time that can't be read. */
    BAD_DATE,

    /** Any other missing, wrong or unexpected key (see [BackupProblem.BadGame.field]). */
    BAD_FIELD,
}
