#!/usr/bin/env python3
"""Turns a dump of the web version's football tables into a TeamBayes backup file.

    python3 -I tools/webimport/convert.py <dump.json> <out.json> --zone Europe/London \
        [--starting-mu 25] [--starting-mu-file mus.json]

Python 3.9+ standard library only. No network, no database. See README.md.

The output is backup format version 1. The phone checks the same limits this
script checks, so a bad dump fails here on the laptop instead of on the phone.
"""

import argparse
import datetime as dt
import json
import math
import os
import re
import sys
import tempfile
import unicodedata
from pathlib import Path

try:
    from zoneinfo import ZoneInfo, ZoneInfoNotFoundError
except ImportError:  # pragma: no cover - Python older than 3.9
    sys.exit("This needs Python 3.9 or newer.")

BACKUP_FORMAT = "teambayes-backup"
BACKUP_VERSION = 1
EXPORTED_BY = "TeamBayes web import"
TALLIES_NAME = "reference-tallies.json"

MAX_NAME_LENGTH = 60
MAX_ID_LENGTH = 64
MAX_PLAYERS = 2000
MAX_GAMES = 50000
MAX_PLAYERS_PER_GAME = 64
MAX_GOALS = 99
MIN_MU, MAX_MU = 0.0, 50.0
DEFAULT_MU = 25.0

ID_RE = re.compile(r"[A-Za-z0-9_-]{1,64}")
TIMESTAMP_RE = re.compile(
    r"(\d{4})-(\d{2})-(\d{2})[T ](\d{2}):(\d{2}):(\d{2})(?:\.(\d{1,9}))?(Z|[+-]\d{2}(?::?\d{2})?)\Z"
)
DATE_RE = re.compile(r"(\d{4})-(\d{2})-(\d{2})\Z")
EXPORTED_AT_RE = re.compile(r"\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}\.\d{3}Z\Z")

TESTDATA_DIR = Path(__file__).resolve().parent / "testdata"


class ConvertError(Exception):
    """A problem with the dump, in words the owner can act on."""


# ---------------------------------------------------------------- names

# Mirrors normaliseName in app/.../data/Names.kt: NFC, trim, collapse whitespace runs.
# Kotlin's trim() drops Char.isWhitespace (separators plus \t\n\v\f\r and 0x1C-0x1F);
# its collapse regex is [\s\p{Z}]+ (separators plus \t\n\v\f\r).
_TRIM_CONTROLS = "\t\n\x0b\x0c\r\x1c\x1d\x1e\x1f"
_COLLAPSE_CONTROLS = "\t\n\x0b\x0c\r"


def _is_separator(ch):
    return unicodedata.category(ch).startswith("Z")


def normalise_name(name):
    s = unicodedata.normalize("NFC", name)
    start, end = 0, len(s)
    while start < end and (_is_separator(s[start]) or s[start] in _TRIM_CONTROLS):
        start += 1
    while end > start and (_is_separator(s[end - 1]) or s[end - 1] in _TRIM_CONTROLS):
        end -= 1
    s = s[start:end]
    out = []
    in_run = False
    for ch in s:
        if _is_separator(ch) or ch in _COLLAPSE_CONTROLS:
            if not in_run:
                out.append(" ")
            in_run = True
        else:
            out.append(ch)
            in_run = False
    return "".join(out)


def has_control_character(s):
    """The phone refuses a name with an ISO control character (Kotlin's Character.isISOControl:
    U+0000-U+001F and U+007F-U+009F) left after tidying."""
    return any(ord(ch) <= 0x1F or 0x7F <= ord(ch) <= 0x9F for ch in s)


def has_lone_surrogate(s):
    """Half of a character outside the basic range (JSON can carry one as a \\u escape). The
    phone's reader refuses it, and it can't even be written as UTF-8."""
    return any(0xD800 <= ord(ch) <= 0xDFFF for ch in s)


def utf16_length(s):
    """Kotlin's String.length counts UTF-16 units, so we do too."""
    return len(s.encode("utf-16-le")) // 2


# ---------------------------------------------------------------- times

def parse_timestamp(text, what):
    """Returns whole microseconds since 1970-01-01 UTC."""
    m = TIMESTAMP_RE.match(text) if isinstance(text, str) else None
    if not m:
        raise ConvertError(f"{what} is not a timestamp like 2026-07-05T14:03:23.927317+00:00.")
    y, mo, d, h, mi, s, frac, off = m.groups()
    try:
        if off == "Z":
            offset = dt.timezone.utc
        else:
            digits = off[1:].replace(":", "")
            hh, mm = int(digits[:2]), int(digits[2:] or 0)
            delta = dt.timedelta(hours=hh, minutes=mm)
            offset = dt.timezone(delta if off[0] == "+" else -delta)
        moment = dt.datetime(int(y), int(mo), int(d), int(h), int(mi), int(s), tzinfo=offset)
    except ValueError:
        raise ConvertError(f"{what} is not a real date and time.") from None
    micros = int((frac or "").ljust(6, "0")[:6] or 0)
    whole = (moment - dt.datetime(1970, 1, 1, tzinfo=dt.timezone.utc)) // dt.timedelta(seconds=1)
    return whole * 1_000_000 + micros


def parse_date(text, what):
    m = DATE_RE.match(text) if isinstance(text, str) else None
    if not m:
        raise ConvertError(f"{what} is not a date like 2026-05-14.")
    try:
        return dt.date(int(m.group(1)), int(m.group(2)), int(m.group(3)))
    except ValueError:
        raise ConvertError(f"{what} is not a real date.") from None


def format_utc_ms(millis):
    """UTC with exactly three millisecond digits and a Z, e.g. 2026-07-22T14:03:24.665Z."""
    moment = dt.datetime(1970, 1, 1, tzinfo=dt.timezone.utc) + dt.timedelta(milliseconds=millis)
    return moment.strftime("%Y-%m-%dT%H:%M:%S") + f".{millis % 1000:03d}Z"


def format_played_at(moment):
    """Local time with its offset, no fraction: 2026-05-14T12:00:00+01:00, or ...Z for UTC."""
    offset = moment.utcoffset()
    base = moment.strftime("%Y-%m-%dT%H:%M:%S")
    if offset == dt.timedelta(0):
        return base + "Z"
    minutes = int(offset.total_seconds() // 60)
    sign = "+" if minutes >= 0 else "-"
    minutes = abs(minutes)
    return f"{base}{sign}{minutes // 60:02d}:{minutes % 60:02d}"


def millis_of(moment):
    return (moment - dt.datetime(1970, 1, 1, tzinfo=dt.timezone.utc)) // dt.timedelta(milliseconds=1)


# ---------------------------------------------------------------- input checks

def _table(dump, key):
    if not isinstance(dump, dict) or not isinstance(dump.get(key), list):
        raise ConvertError(f"The dump has no '{key}' list. Did you export it with the query in the README?")
    return dump[key]


def _field(row, key, kinds, what, nullable=False):
    if not isinstance(row, dict):
        raise ConvertError(f"{what} is not an object.")
    if key not in row:
        raise ConvertError(f"{what} has no '{key}'.")
    value = row[key]
    if value is None and nullable:
        return None
    ok = isinstance(value, kinds) and (kinds is bool or not isinstance(value, bool))
    if not ok:
        raise ConvertError(f"{what} has a '{key}' of the wrong kind.")
    return value


def _check_id(value, what):
    if not ID_RE.fullmatch(value):
        raise ConvertError(f"{what} has an id the phone would refuse (1-64 letters, digits, '-' or '_').")


def _mu(value, what):
    if isinstance(value, bool) or not isinstance(value, (int, float)) or not math.isfinite(value):
        raise ConvertError(f"{what} must be a number.")
    value = float(value)
    if not MIN_MU <= value <= MAX_MU:
        raise ConvertError(f"{what} must be between {MIN_MU:g} and {MAX_MU:g}.")
    return value


def load_mu_overrides(path):
    try:
        with open(path, "r", encoding="utf-8-sig") as f:
            data = json.load(f)
    except (OSError, ValueError) as e:
        raise ConvertError(f"Can't read the starting-mu file: {e}") from None
    if not isinstance(data, dict):
        raise ConvertError("The starting-mu file must be a JSON object of player id to number.")
    return {k: _mu(v, f"The starting value for player {k}") for k, v in data.items()}


# ---------------------------------------------------------------- conversion

def convert(dump, zone_name, now, default_mu=DEFAULT_MU, mu_overrides=None):
    """Returns (players, games, report). `now` is an aware datetime used for the future-date check."""
    mu_overrides = mu_overrides or {}
    default_mu = _mu(default_mu, "--starting-mu")
    try:
        zone = ZoneInfo(zone_name)
    except (ZoneInfoNotFoundError, ValueError, OSError):
        raise ConvertError(f"'{zone_name}' is not a time zone name (try Europe/London).") from None
    latest = now + dt.timedelta(days=1)

    # ---- players
    rows = _table(dump, "social_players")
    if len(rows) > MAX_PLAYERS:
        raise ConvertError(f"There are {len(rows)} players; the phone accepts at most {MAX_PLAYERS}.")
    players = {}
    names = {}
    for row in rows:
        pid = _field(row, "id", str, "A player")
        what = f"Player {pid}"
        _check_id(pid, what)
        if pid in players:
            raise ConvertError(f"Player {pid} appears twice.")
        name = normalise_name(_field(row, "name", str, what))
        if not name:
            raise ConvertError(f"{what} has a blank name.")
        if has_lone_surrogate(name):
            raise ConvertError(f"{what} has a name with half a character in it (a broken emoji, say). "
                               "Fix the name in the web version first.")
        if utf16_length(name) > MAX_NAME_LENGTH:
            raise ConvertError(f"{what} has a name longer than {MAX_NAME_LENGTH} characters.")
        if has_control_character(name):
            raise ConvertError(f"{what} has a name with a control character in it (an invisible code, "
                               "such as a bell or a null). Fix the name in the web version first.")
        key = name.lower()
        if key in names:
            raise ConvertError(
                f"Players {names[key]} and {pid} have the same name '{name}' (ignoring capitals). "
                "Rename one of them in the web version first."
            )
        names[key] = pid
        active = _field(row, "active", bool, what)
        joined = parse_timestamp(_field(row, "joined_at", str, what), f"{what}'s joined_at")
        created_ms = joined // 1000
        _check_range(created_ms, latest, f"{what}'s joined_at")
        players[pid] = {
            "id": pid,
            "name": name,
            "active": active,
            "startingMu": mu_overrides.get(pid, default_mu),
            "createdAt": created_ms,
        }
    if not players:
        raise ConvertError("The dump has no players.")
    unknown = sorted(set(mu_overrides) - set(players))
    if unknown:
        raise ConvertError(f"The starting-mu file names player {unknown[0]}, who isn't in the dump.")

    # ---- games
    # Rows the phone can't use are skipped and reported (game id and date only).
    rows = _table(dump, "social_games")
    if len(rows) > MAX_GAMES:
        raise ConvertError(f"There are {len(rows)} games; the phone accepts at most {MAX_GAMES}.")
    games = {}      # every web game id seen -> converted game, or None if skipped
    skipped = []
    for row in rows:
        gid = _field(row, "id", str, "A game")
        _check_id(gid, f"Game {gid}")
        if gid in games:
            raise ConvertError(f"Game {gid} appears twice.")
        played = parse_date(_field(row, "played_at", str, f"Game {gid}"), f"Game {gid}'s played_at")
        what = f"game on {played.isoformat()} (id {gid})"
        games[gid] = None  # reserved; stays None if the game is skipped
        status = _field(row, "status", str, what)
        if status not in ("pending", "final"):
            raise ConvertError(f"The {what} has a status '{status}'; expected pending or final.")
        if status == "pending":
            skipped.append(f"Skipped the pending {what}: the phone has no place for it.")
            continue
        winner = _field(row, "winner", str, what, nullable=True)
        if winner is None:
            skipped.append(f"Skipped the {what}: it is finished but has no winner.")
            continue
        if winner not in ("a", "b", "draw"):
            raise ConvertError(f"The {what} has a winner '{winner}'; expected a, b or draw.")
        score_a = _field(row, "score_a", int, what, nullable=True)
        score_b = _field(row, "score_b", int, what, nullable=True)
        if (score_a is None) != (score_b is None):
            skipped.append(f"Skipped the {what}: only one side's score is filled in.")
            continue
        for s_ in (score_a, score_b):
            if s_ is not None and not 0 <= s_ <= MAX_GOALS:
                raise ConvertError(f"The {what} has a score outside 0-{MAX_GOALS}.")
        dropped_note = None
        if score_a is not None and score_winner(score_a, score_b) != winner:
            # The recorded winner is the truth; a score that says otherwise isn't a score
            # anyone can trust. Left out, the game shows "Score not recorded" on the phone.
            # Reported only if the game itself makes it into the backup (see below).
            dropped_note = (f"Left out the score of the {what}: {score_a}-{score_b} doesn't match "
                            f"its recorded winner ({WINNER_WORDS[winner]}).")
            score_a = score_b = None
        selection = _field(row, "selection", str, what, nullable=True) if "selection" in row else None
        if selection is None:
            selection = "unknown"
        elif selection not in ("generated", "edited", "manual"):
            raise ConvertError(f"The {what} has a selection '{selection}' the phone doesn't know.")
        source = _field(row, "source", str, what)
        if source not in ("app", "import"):
            raise ConvertError(f"The {what} has a source '{source}'; expected app or import.")
        created_us = parse_timestamp(_field(row, "created_at", str, what), f"The {what}'s created_at")
        noon = dt.datetime(played.year, played.month, played.day, 12, tzinfo=zone)
        played_ms = millis_of(noon)
        _check_range(played_ms, latest, f"The {what}: the played date")
        games[gid] = {
            "id": gid,
            "date": played,
            "label": what,
            "playedMs": played_ms,
            "playedAt": format_played_at(noon),
            "created_us": created_us,
            "selection": selection,
            "source": source,
            "winner": {"a": "bibs", "b": "nonBibs", "draw": "draw"}[winner],
            "score": None if score_a is None else {"bibs": score_a, "nonBibs": score_b},
            "droppedNote": dropped_note,
            "bibs": [],
            "nonBibs": [],
        }

    # ---- appearances
    seen = set()
    for row in _table(dump, "social_appearances"):
        gid = _field(row, "game_id", str, "An appearance")
        pid = _field(row, "player_id", str, "An appearance")
        if gid not in games:
            skipped.append(f"Skipped an appearance by player {pid} in game {gid}: that game isn't in the dump.")
            continue
        game = games[gid]
        if game is None:  # skipped game: its line-up goes with it
            continue
        what = game["label"]
        if pid not in players:
            skipped.append(f"Skipped an appearance in the {what}: player {pid} isn't in the dump.")
            continue
        team = _field(row, "team", str, f"The {what}, player {pid}")
        if team not in ("a", "b"):
            raise ConvertError(f"The {what} has player {pid} on team '{team}'; expected a or b.")
        goals = _field(row, "goals", int, f"The {what}, player {pid}", nullable=True)
        if goals is None:
            goals = 0
        if not 0 <= goals <= MAX_GOALS:
            raise ConvertError(f"The {what} gives player {pid} goals outside 0-{MAX_GOALS}.")
        if (gid, pid) in seen:
            raise ConvertError(f"The {what} lists player {pid} twice.")
        seen.add((gid, pid))
        game["bibs" if team == "a" else "nonBibs"].append({"player": pid, "goals": goals})

    kept = {}
    for gid, game in games.items():
        if game is None:
            continue
        what = game["label"]
        if not game["bibs"] or not game["nonBibs"]:
            skipped.append(f"Skipped the {what}: one team has no players.")
            continue
        if len(game["bibs"]) + len(game["nonBibs"]) > MAX_PLAYERS_PER_GAME:
            raise ConvertError(f"The {what} has more than {MAX_PLAYERS_PER_GAME} players.")
        for side in ("bibs", "nonBibs"):
            game[side].sort(key=lambda p: p["player"])
        kept[gid] = game

    # ---- created_at: cut to ms; same-day ties bumped so replay order is unambiguous
    by_day = {}
    for game in kept.values():
        by_day.setdefault(game["date"], []).append(game)
    bumps = []
    for day_games in by_day.values():
        day_games.sort(key=lambda g: (g["created_us"], g["id"]))
        previous = None
        for game in day_games:
            ms = game["created_us"] // 1000
            if previous is not None and ms <= previous:
                ms = previous + 1
                bumps.append(f"Nudged the {game['label']} by +1 ms so it replays after the earlier game that day.")
            game["createdMs"] = ms
            previous = ms
            _check_range(ms, latest, f"{game['label']}: created_at")
    ordered = sorted(kept.values(), key=lambda g: (g["playedMs"], g["createdMs"], g["id"]))
    out_players = sorted(players.values(), key=lambda p: (p["createdAt"], p["id"]))
    # Only games that are in the backup: a skipped game's score isn't "left out", it's gone.
    dropped = [g["droppedNote"] for g in ordered if g["droppedNote"]]
    report = {"skipped": skipped, "bumps": bumps, "dropped": dropped}
    return out_players, ordered, report


def _check_range(millis, latest, what):
    # The phone's rule: nothing more than a day after the file's exportedAt (which is now).
    # There is no earliest date, as on the phone.
    if millis > millis_of(latest):
        raise ConvertError(f"{what} is in the future.")


# ---------------------------------------------------------------- output

def build_backup(players, games, exported_at):
    return {
        "format": BACKUP_FORMAT,
        "version": BACKUP_VERSION,
        "exportedAt": exported_at,
        "exportedBy": EXPORTED_BY,
        "players": [
            {
                "id": p["id"],
                "name": p["name"],
                "active": p["active"],
                "startingMu": p["startingMu"],
                "createdAt": format_utc_ms(p["createdAt"]),
            }
            for p in players
        ],
        "games": [
            {
                "id": g["id"],
                "playedAt": g["playedAt"],
                "createdAt": format_utc_ms(g["createdMs"]),
                "selection": g["selection"],
                "source": g["source"],
                "winner": g["winner"],
                "score": g["score"],
                "bibs": g["bibs"],
                "nonBibs": g["nonBibs"],
            }
            for g in games
        ],
    }


def render(backup):
    """2-space indent, keys in insertion order, UTF-8, final newline. Floats use repr (shortest round-trip)."""
    return json.dumps(backup, indent=2, ensure_ascii=False, allow_nan=False) + "\n"


WINNER_WORDS = {"a": "team a", "b": "team b", "draw": "a draw"}


def score_winner(score_a, score_b):
    """Who a score says won, in the web's letters: a, b or draw."""
    return "a" if score_a > score_b else "b" if score_b > score_a else "draw"


def reference_tallies(players, games):
    """Per player id: games, wins, draws, losses, goals, form (last 5 results, oldest first, w/d/l).

    Worked out the web's way (server/social/ratings.js and handlers/social-rankings.js):
    a win is the recorded winner, never the score; goals add up recorded goals only (NULL counts
    as none); form is the chronological results cut to the last five. `games` must already be in
    replay order, which is what convert() returns.
    """
    tally = {p["id"]: {"games": 0, "wins": 0, "draws": 0, "losses": 0, "goals": 0, "form": []}
             for p in sorted(players, key=lambda p: p["id"])}
    for g in games:
        for side in ("bibs", "nonBibs"):
            for a in g[side]:
                t = tally[a["player"]]
                t["games"] += 1
                t["goals"] += a["goals"]
                if g["winner"] == "draw":
                    t["draws"] += 1
                    t["form"].append("d")
                elif g["winner"] == side:
                    t["wins"] += 1
                    t["form"].append("w")
                else:
                    t["losses"] += 1
                    t["form"].append("l")
    for t in tally.values():
        t["form"] = t["form"][-5:]
    return tally


def summary_lines(players, games, report):
    lines = [f"Converted {len(players)} players and {len(games)} games."]
    if games:
        lines.append(f"First game {games[0]['date'].isoformat()}, last game {games[-1]['date'].isoformat()}.")
    unscored = sum(1 for g in games if g["score"] is None)
    unknown = sum(1 for g in games if g["selection"] == "unknown")
    imported = sum(1 for g in games if g["source"] == "import")
    lines.append(f"{unscored} game(s) have no score recorded; {unknown} have no team-selection record; "
                 f"{imported} came from the original import.")
    lines.append(f"Skipped {len(report['skipped'])} row(s). Nudged {len(report['bumps'])} same-day tie(s).")
    lines.append(f"Left out {len(report['dropped'])} score(s) that didn't match the recorded winner; "
                 "those games show \"Score not recorded\".")
    lines.append("")
    lines.append("Check these against the web version (games / won / drawn / lost / goals):")
    tally = reference_tallies(players, games)
    width = max(utf16_length(p["name"]) for p in players)
    for p in players:
        t = tally[p["id"]]
        flag = "" if p["active"] else "  (inactive)"
        lines.append(f"  {p['name']:<{width}}  {t['games']:>3} / {t['wins']:>3} / {t['draws']:>3} / "
                     f"{t['losses']:>3} / {t['goals']:>3}{flag}")
    return lines


# ---------------------------------------------------------------- path guard

def inside_git_repo(path):
    """True if `path` (resolved) sits inside any directory that has a .git entry."""
    p = Path(path).resolve()
    for parent in [p, *p.parents]:
        if (parent / ".git").exists():
            return True
    return False


def check_path_allowed(path, role, test_mode):
    if not inside_git_repo(path):
        return
    resolved = Path(path).resolve()
    if test_mode and (resolved == TESTDATA_DIR or TESTDATA_DIR in resolved.parents):
        return
    raise ConvertError(
        f"The {role} file {path} is inside a git repository, so it could be committed by accident. "
        "Keep real dumps and backups in ~/teambayes-private/ instead."
    )


# ---------------------------------------------------------------- command line

def write_atomically(path, text):
    directory = os.path.dirname(os.path.abspath(path))
    fd, tmp = tempfile.mkstemp(dir=directory, prefix=".convert-", suffix=".tmp")
    try:
        with os.fdopen(fd, "w", encoding="utf-8", newline="\n") as f:
            f.write(text)
        os.replace(tmp, path)
    except BaseException:
        if os.path.exists(tmp):
            os.unlink(tmp)
        raise


def run(argv, now=None, stderr=None):
    stderr = stderr or sys.stderr
    parser = argparse.ArgumentParser(description="Convert a web-version dump into a TeamBayes backup file.")
    parser.add_argument("dump")
    parser.add_argument("out")
    parser.add_argument("--zone", required=True, help="time zone the games were played in, e.g. Europe/London")
    parser.add_argument("--starting-mu", type=float, default=DEFAULT_MU)
    parser.add_argument("--starting-mu-file")
    parser.add_argument("--test", action="store_true", help="allow paths under tools/webimport/testdata/")
    parser.add_argument("--exported-at", help="fixed exportedAt like 2027-01-01T18:30:05.120Z (for tests)")
    args = parser.parse_args(argv)

    try:
        now = now or dt.datetime.now(dt.timezone.utc)
        for role, path in (("input", args.dump), ("output", args.out)):
            check_path_allowed(path, role, args.test)
        if args.starting_mu_file:
            check_path_allowed(args.starting_mu_file, "starting-mu", args.test)
        if args.exported_at:
            if not EXPORTED_AT_RE.match(args.exported_at):
                raise ConvertError("--exported-at must look like 2027-01-01T18:30:05.120Z.")
            exported_at = args.exported_at
        else:
            exported_at = format_utc_ms(millis_of(now))
        try:
            with open(args.dump, "r", encoding="utf-8-sig") as f:
                dump = json.load(f)
        except (OSError, ValueError) as e:
            raise ConvertError(f"Can't read the dump {args.dump}: {e}") from None
        overrides = load_mu_overrides(args.starting_mu_file) if args.starting_mu_file else None
        players, games, report = convert(dump, args.zone, now, args.starting_mu, overrides)
        text = render(build_backup(players, games, exported_at))
        tallies_text = render(reference_tallies(players, games))
        tallies_path = os.path.join(os.path.dirname(os.path.abspath(args.out)), TALLIES_NAME)
        write_atomically(args.out, text)
        write_atomically(tallies_path, tallies_text)
    except ConvertError as e:
        print(f"Can't convert this dump: {e}", file=stderr)
        print("No output file was written.", file=stderr)
        return 1
    for line in report["skipped"]:
        print(f"Warning: {line}", file=stderr)
    for line in report["dropped"]:
        print(f"Note: {line}", file=stderr)
    for line in report["bumps"]:
        print(f"Note: {line}", file=stderr)
    for line in summary_lines(players, games, report):
        print(line, file=stderr)
    return 0


if __name__ == "__main__":
    sys.exit(run(sys.argv[1:]))
