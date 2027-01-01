"""Tests for convert.py. Run from the repo root:

    python3 -I -m unittest discover -s tools/webimport

(Under -I the current folder is not searched, so `unittest tools/webimport/test_convert.py`
can't find the package; `discover -s` adds this folder itself. Without -I both forms work.)
"""

import copy
import datetime as dt
import io
import json
import os
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import convert  # noqa: E402

HERE = Path(__file__).resolve().parent
TESTDATA = HERE / "testdata"
NOW = dt.datetime(2027, 1, 1, 18, 30, 5, tzinfo=dt.timezone.utc)
EXPORTED_AT = "2027-01-01T18:30:05.120Z"
ZONE = "Europe/London"


def player(n, name, joined="2026-07-05T14:03:23.927317+00:00", active=True):
    return {"id": f"p-{n}", "name": name, "active": active, "joined_at": joined, "seed_note": None}


def game(n, played="2026-05-14", created="2026-07-05T14:03:24.665216+00:00", winner="a",
         score=(None, None), selection=None, status="final", source="import"):
    return {"id": f"g-{n}", "played_at": played, "status": status, "winner": winner,
            "score_a": score[0], "score_b": score[1], "source": source,
            "created_at": created, "selection": selection}


def app(g, p, team, goals=None):
    return {"game_id": f"g-{g}", "player_id": f"p-{p}", "team": team, "goals": goals}


def small_dump():
    return {
        "social_players": [player(1, "Ottoline"), player(2, "Bramwell")],
        "social_games": [game(1)],
        "social_appearances": [app(1, 1, "a"), app(1, 2, "b")],
        "social_ratings": [],
    }


def invented():
    return json.loads((TESTDATA / "web-dump-invented.json").read_text(encoding="utf-8"))


def run_convert(dump, zone=ZONE, **kw):
    players, games, report = convert.convert(copy.deepcopy(dump), zone, NOW, **kw)
    return convert.build_backup(players, games, EXPORTED_AT), report


class Base(unittest.TestCase):
    def error_of(self, dump, **kw):
        with self.assertRaises(convert.ConvertError) as cm:
            run_convert(dump, **kw)
        return str(cm.exception)

    def cli(self, args, **kw):
        err = io.StringIO()
        code = convert.run(args, now=NOW, stderr=err, **kw)
        return code, err.getvalue()


class GoldenTest(Base):
    def test_invented_dump_matches_expected_file(self):
        backup, _ = run_convert(invented())
        self.assertEqual(convert.render(backup), (TESTDATA / "expected-backup.json").read_text(encoding="utf-8"))

    def test_command_line_writes_backup_and_reference_tallies(self):
        with tempfile.TemporaryDirectory() as d:
            out = os.path.join(d, "out.json")
            code, err = self.cli([str(TESTDATA / "web-dump-invented.json"), out, "--zone", ZONE,
                                  "--test", "--exported-at", EXPORTED_AT])
            self.assertEqual(code, 0, err)
            self.assertEqual(Path(out).read_text(encoding="utf-8"),
                             (TESTDATA / "expected-backup.json").read_text(encoding="utf-8"))
            self.assertEqual(Path(d, "reference-tallies.json").read_text(encoding="utf-8"),
                             (TESTDATA / "expected-reference-tallies.json").read_text(encoding="utf-8"))
            self.assertIn("Converted 14 players and 27 games.", err)
            self.assertIn("pending game on 2026-12-23", err)
            self.assertIn("has no winner", err)
            self.assertIn("only one side's score", err)
            self.assertIn("one team has no players", err)
            self.assertIn("that game isn't in the dump", err)
            self.assertIn("Skipped 8 row(s). Nudged 1 same-day tie(s).", err)
            self.assertIn("Note: Left out the score of the game on 2026-12-10", err)
            self.assertIn("doesn't match its recorded winner (team a)", err)
            self.assertIn("Left out 1 score(s) that didn't match the recorded winner", err)
            self.assertIn("Hyacinth", err)

    def test_keys_in_order_and_source_and_uuids_carry_through(self):
        backup, _ = run_convert(invented())
        self.assertEqual(list(backup), ["format", "version", "exportedAt", "exportedBy", "players", "games"])
        g = backup["games"][0]
        self.assertEqual(list(g), ["id", "playedAt", "createdAt", "selection", "source", "winner",
                                   "score", "bibs", "nonBibs"])
        self.assertEqual([x["source"] for x in backup["games"]], ["import"] * 17 + ["app"] * 10)
        web = {p["id"] for p in invented()["social_players"]}
        self.assertEqual({p["id"] for p in backup["players"]}, web)

    def test_reference_tallies_match_committed_file(self):
        p, g, _ = convert.convert(invented(), ZONE, NOW)
        self.assertEqual(convert.render(convert.reference_tallies(p, g)),
                         (TESTDATA / "expected-reference-tallies.json").read_text(encoding="utf-8"))

    def test_tallies_hand_checked(self):
        # Hyacinth joined late: 3 December (her side lost), 10 December (her side won, though the
        # score says otherwise: the winner decides) and 17 December (a draw).
        p, g, _ = convert.convert(invented(), ZONE, NOW)
        t = convert.reference_tallies(p, g)
        self.assertEqual(t["0b1f7c52-1111-4a10-8a01-000000000012"],
                         {"games": 3, "wins": 1, "draws": 1, "losses": 1, "goals": 0, "form": ["l", "w", "d"]})
        # Marguerite plays once, and won.
        self.assertEqual(t["0b1f7c52-1111-4a10-8a01-000000000013"],
                         {"games": 1, "wins": 1, "draws": 0, "losses": 0, "goals": 0, "form": ["w"]})
        # Tobias never plays (his only line-up is in a pending game).
        self.assertEqual(t["0b1f7c52-1111-4a10-8a01-000000000014"],
                         {"games": 0, "wins": 0, "draws": 0, "losses": 0, "goals": 0, "form": []})

    def test_tallies_match_a_plain_recount_of_the_raw_dump(self):
        dump = invented()
        ok = {g["id"]: g for g in dump["social_games"]
              if g["status"] == "final" and g["winner"] and (g["score_a"] is None) == (g["score_b"] is None)}
        known = {p["id"] for p in dump["social_players"]}
        lines = {}
        for a in dump["social_appearances"]:
            if a["game_id"] in ok and a["player_id"] in known:
                lines.setdefault(a["game_id"], []).append(a)
        want = {pid: [0, 0, 0, 0, 0] for pid in known}
        for gid, apps in lines.items():
            if {a["team"] for a in apps} != {"a", "b"}:
                continue  # a team with nobody in it is skipped
            for a in apps:
                w = ok[gid]["winner"]
                r = want[a["player_id"]]
                r[0] += 1
                r[4] += a["goals"] or 0
                r[2 if w == "draw" else (1 if w == a["team"] else 3)] += 1
        p, g, _ = convert.convert(invented(), ZONE, NOW)
        got = {k: [v["games"], v["wins"], v["draws"], v["losses"], v["goals"]]
               for k, v in convert.reference_tallies(p, g).items()}
        want = {k: [v[0], v[1], v[2], v[3], v[4]] for k, v in want.items()}
        self.assertEqual(got, want)


def shared_rules():
    return json.loads((TESTDATA / "shared-rules.json").read_text(encoding="ascii"))


class SharedRulesTest(Base):
    """testdata/shared-rules.json lists inputs the phone's reader refuses or accepts; the
    phone's SharedRulesTest.kt reads the same table, so the two sets of rules can't drift
    apart silently. An error names the row by id, never by name."""

    def test_the_phone_tests_use_an_identical_copy(self):
        copy_ = HERE.parents[1] / "app/src/test/resources/backup/shared-rules.json"
        self.assertEqual(copy_.read_bytes(), (TESTDATA / "shared-rules.json").read_bytes())

    def one_player(self, name):
        return {**small_dump(), "social_players": [player(1, name), player(2, "Bramwell")]}

    def test_bad_names_are_refused_naming_the_row_by_id(self):
        for name in shared_rules()["badNames"]:
            with self.subTest(name=ascii(name)):
                msg = self.error_of(self.one_player(name))
                self.assertIn("p-1", msg)
                if name.strip():
                    self.assertNotIn(name, msg)

    def test_good_names_are_accepted(self):
        for name in shared_rules()["goodNames"]:
            with self.subTest(name=ascii(name)):
                run_convert(self.one_player(name))

    def test_duplicate_pairs_are_refused_and_distinct_pairs_accepted(self):
        rules = shared_rules()
        for first, second in rules["duplicateNamePairs"]:
            with self.subTest(pair=ascii((first, second))):
                d = {**small_dump(), "social_players": [player(1, first), player(2, second)]}
                self.assertIn("same name", self.error_of(d))
        for first, second in rules["distinctNamePairs"]:
            with self.subTest(pair=ascii((first, second))):
                run_convert({**small_dump(), "social_players": [player(1, first), player(2, second)]})

    def test_ids(self):
        rules = shared_rules()
        for pid in rules["badIds"]:
            with self.subTest(id=pid):
                d = small_dump()
                d["social_players"][0]["id"] = pid
                d["social_appearances"][0]["player_id"] = pid
                self.assertIn("id the phone would refuse", self.error_of(d))
                g = small_dump()
                g["social_games"][0]["id"] = pid
                for a in g["social_appearances"]:
                    a["game_id"] = pid
                self.assertIn("id the phone would refuse", self.error_of(g))
        for pid in rules["goodIds"]:
            with self.subTest(id=pid):
                d = small_dump()
                d["social_players"][0]["id"] = pid
                d["social_appearances"][0]["player_id"] = pid
                run_convert(d)

    def test_goals_scores_and_starting_values(self):
        rules = shared_rules()
        for goals in rules["badGoals"]:
            with self.subTest(goals=goals):
                d = small_dump()
                d["social_appearances"][0]["goals"] = goals
                self.assertIn("goals outside", self.error_of(d))
        for score in rules["badScores"]:
            with self.subTest(score=score):
                d = small_dump()
                d["social_games"][0]["score_a"], d["social_games"][0]["score_b"] = score, 0
                self.assertIn("score outside", self.error_of(d))
        for mu in rules["badStartingMu"]:
            with self.subTest(mu=mu):
                self.assertIn("between", self.error_of(small_dump(), default_mu=mu))


class GitIgnoreTest(unittest.TestCase):
    """The .gitignore is the second net under real data: every real-data name the
    README mentions is ignored wherever it lands, and the invented test data isn't."""

    REAL = [
        "web-dump.json",
        "web-import.json",
        "teambayes-backup.json",
        "teambayes-backup-2027-01-01.json",
        "reference-tallies.json",
        "before-restore.json",
    ]
    PLACES = ["", "tools/webimport/", "tools/webimport/testdata/", "app/"]
    TRACKED = [
        "tools/webimport/testdata/web-dump-invented.json",
        "tools/webimport/testdata/expected-backup.json",
        "tools/webimport/testdata/expected-reference-tallies.json",
        "app/src/test/resources/backup/expected-backup.json",
        "app/src/test/resources/backup/expected-reference-tallies.json",
        "app/src/test/resources/fixtures/webimport-replay.json",
    ]

    def ignored(self, path):
        import shutil
        import subprocess
        git = shutil.which("git")
        if git is None:
            self.skipTest("git isn't installed")
        root = HERE.parents[1]
        result = subprocess.run(
            [git, "check-ignore", "--no-index", "-q", path],
            cwd=root, capture_output=True, check=False,
        )
        if result.returncode not in (0, 1):
            self.skipTest("not inside the git checkout")
        return result.returncode == 0

    def test_real_data_names_are_ignored_everywhere(self):
        for place in self.PLACES:
            for name in self.REAL:
                with self.subTest(path=place + name):
                    self.assertTrue(self.ignored(place + name))

    def test_invented_test_data_is_not_ignored(self):
        for path in self.TRACKED:
            with self.subTest(path=path):
                self.assertFalse(self.ignored(path))


class KotlinCopyTest(unittest.TestCase):
    def test_the_phone_tests_use_identical_copies_of_the_expected_files(self):
        for name in ("expected-backup.json", "expected-reference-tallies.json"):
            copy_ = HERE.parents[1] / "app/src/test/resources/backup" / name
            self.assertEqual(copy_.read_bytes(), (TESTDATA / name).read_bytes(),
                             f"Copy testdata/{name} to app/src/test/resources/backup/ (see README)")


class InventedDataCoverageTest(Base):
    """The invented dump must keep exercising what real data does."""

    def test_it_has_the_edge_cases(self):
        backup, report = run_convert(invented())
        games, players = backup["games"], backup["players"]
        self.assertGreaterEqual(len(games), 25)
        self.assertTrue(12 <= len(players) <= 14)
        self.assertGreater(sum(g["score"] is None for g in games), len(games) // 2)
        self.assertTrue(any(g["score"] and g["score"]["bibs"] == g["score"]["nonBibs"] for g in games))
        self.assertTrue({g["winner"] for g in games} == {"bibs", "nonBibs", "draw"})
        self.assertTrue({g["selection"] for g in games} == {"unknown", "generated", "edited", "manual"})
        self.assertTrue({g["source"] for g in games} == {"app", "import"})
        self.assertTrue(any(len(g["bibs"]) != len(g["nonBibs"]) for g in games))
        self.assertTrue(any(not p["active"] for p in players))
        days = [g["playedAt"][:10] for g in games]
        self.assertTrue(len(days) != len(set(days)), "two games on one day")
        self.assertEqual({g["playedAt"][19:] for g in games}, {"Z", "+01:00"})
        # The web recorded team a winning 1-3 on 2026-12-10: the score is left out, the winner kept.
        self.assertFalse(any(g["score"] and convert.score_winner(g["score"]["bibs"], g["score"]["nonBibs"])
                             != {"bibs": "a", "nonBibs": "b", "draw": "draw"}[g["winner"]] for g in games),
                         "no score contradicts its winner")
        self.assertEqual(len(report["dropped"]), 1)
        self.assertIn("game on 2026-12-10", report["dropped"][0])
        played = {a["player"] for g in games for a in g["bibs"] + g["nonBibs"]}
        counts = {pid: sum(a["player"] == pid for g in games for a in g["bibs"] + g["nonBibs"]) for pid in played}
        self.assertIn(1, counts.values())
        self.assertTrue(any(p["id"] not in played for p in players), "a player with no games")
        self.assertEqual(len(report["bumps"]), 1)
        self.assertEqual(len(report["skipped"]), 8)
        self.assertTrue(any(p["name"] != p["name"].strip() or "  " in p["name"] for p in invented()["social_players"]))


class TalliesTest(Base):
    def test_form_is_last_five_oldest_first_and_winner_not_score_decides(self):
        d = small_dump()
        d["social_games"] = []
        d["social_appearances"] = []
        # 7 games, p-1 on team a. Winners: a a b b draw a b; game 7 has a score that disagrees.
        for i, w in enumerate("aabbdab", start=1):
            winner = "draw" if w == "d" else w
            score = (0, 5) if i == 7 else (None, None)
            d["social_games"].append(game(i, played=f"2026-06-{i:02d}", winner=winner, score=score))
            d["social_appearances"] += [app(i, 1, "a", 1), app(i, 2, "b")]
        p, g, _ = convert.convert(d, ZONE, NOW)
        t = convert.reference_tallies(p, g)
        self.assertEqual(t["p-1"]["form"], ["l", "l", "d", "w", "l"])
        self.assertEqual((t["p-1"]["games"], t["p-1"]["wins"], t["p-1"]["draws"], t["p-1"]["losses"]), (7, 3, 1, 3))
        self.assertEqual(t["p-1"]["goals"], 7)
        self.assertEqual(t["p-2"]["form"], ["w", "w", "d", "l", "w"])


class TimesTest(Base):
    def test_summer_and_winter_noon_in_london(self):
        d = small_dump()
        d["social_games"] = [game(1, played="2026-05-14"), game(2, played="2026-12-09")]
        d["social_appearances"] += [app(2, 1, "a"), app(2, 2, "b")]
        backup, _ = run_convert(d)
        self.assertEqual([g["playedAt"] for g in backup["games"]],
                         ["2026-05-14T12:00:00+01:00", "2026-12-09T12:00:00Z"])

    def test_other_zone_uses_its_offset(self):
        backup, _ = run_convert(small_dump(), zone="Asia/Kolkata")
        self.assertEqual(backup["games"][0]["playedAt"], "2026-05-14T12:00:00+05:30")

    def test_created_at_is_cut_to_milliseconds_in_utc(self):
        d = small_dump()
        d["social_games"][0]["created_at"] = "2026-07-22T15:03:24.665999+01:00"
        backup, _ = run_convert(d)
        self.assertEqual(backup["games"][0]["createdAt"], "2026-07-22T14:03:24.665Z")

    def test_created_at_without_fraction_gets_three_digits(self):
        d = small_dump()
        d["social_games"][0]["created_at"] = "2026-07-22T14:03:24+00:00"
        backup, _ = run_convert(d)
        self.assertEqual(backup["games"][0]["createdAt"], "2026-07-22T14:03:24.000Z")

    def test_bad_time_zone(self):
        self.assertIn("not a time zone", self.error_of(small_dump(), zone="Mars/Olympus"))


class TieBumpTest(Base):
    def tied(self, creates):
        d = small_dump()
        d["social_games"], d["social_appearances"] = [], []
        for i, created in enumerate(creates, start=1):
            d["social_games"].append(game(i, created=created))
            d["social_appearances"] += [app(i, 1, "a"), app(i, 2, "b")]
        return d

    def test_two_games_tie_later_by_microseconds_gets_one_ms(self):
        d = self.tied(["2026-07-05T14:03:24.665800+00:00", "2026-07-05T14:03:24.665100+00:00"])
        backup, report = run_convert(d)
        self.assertEqual([(g["id"], g["createdAt"]) for g in backup["games"]],
                         [("g-2", "2026-07-05T14:03:24.665Z"), ("g-1", "2026-07-05T14:03:24.666Z")])
        self.assertEqual(len(report["bumps"]), 1)
        self.assertIn("id g-1", report["bumps"][0])

    def test_three_games_tie(self):
        d = self.tied(["2026-07-05T14:03:24.665300+00:00", "2026-07-05T14:03:24.665100+00:00",
                       "2026-07-05T14:03:24.665200+00:00"])
        backup, report = run_convert(d)
        self.assertEqual([(g["id"], g["createdAt"]) for g in backup["games"]],
                         [("g-2", "2026-07-05T14:03:24.665Z"), ("g-3", "2026-07-05T14:03:24.666Z"),
                          ("g-1", "2026-07-05T14:03:24.667Z")])
        self.assertEqual(len(report["bumps"]), 2)

    def test_bump_pushes_past_a_real_neighbour(self):
        d = self.tied(["2026-07-05T14:03:24.665100+00:00", "2026-07-05T14:03:24.665200+00:00",
                       "2026-07-05T14:03:24.666100+00:00"])
        backup, _ = run_convert(d)
        self.assertEqual([g["createdAt"] for g in backup["games"]],
                         ["2026-07-05T14:03:24.665Z", "2026-07-05T14:03:24.666Z", "2026-07-05T14:03:24.667Z"])

    def test_identical_timestamps_tie_by_id(self):
        d = self.tied(["2026-07-05T14:03:24.665100+00:00"] * 2)
        backup, _ = run_convert(d)
        self.assertEqual([(g["id"], g["createdAt"]) for g in backup["games"]],
                         [("g-1", "2026-07-05T14:03:24.665Z"), ("g-2", "2026-07-05T14:03:24.666Z")])

    def test_different_days_are_not_bumped(self):
        d = small_dump()
        d["social_games"] = [game(1, played="2026-05-14"), game(2, played="2026-05-15")]
        d["social_appearances"] += [app(2, 1, "a"), app(2, 2, "b")]
        backup, report = run_convert(d)
        self.assertEqual(report["bumps"], [])
        self.assertEqual(backup["games"][0]["createdAt"], backup["games"][1]["createdAt"])

    def test_skipped_game_does_not_cause_a_bump(self):
        d = small_dump()
        d["social_games"].append(game(2, status="pending", winner=None))
        d["social_appearances"] += [app(2, 1, "a"), app(2, 2, "b")]
        _, report = run_convert(d)
        self.assertEqual(report["bumps"], [])

    def test_bump_is_printed_on_stderr(self):
        with tempfile.TemporaryDirectory() as d:
            src, out = os.path.join(d, "in.json"), os.path.join(d, "out.json")
            Path(src).write_text(json.dumps(invented()))
            code, err = self.cli([src, out, "--zone", ZONE, "--test"])
            if convert.inside_git_repo(d):
                self.skipTest("temp folder is inside a git repo")
            self.assertEqual(code, 0, err)
            self.assertIn("+1 ms", err)


class NamesTest(Base):
    def names(self, *raw):
        d = small_dump()
        d["social_players"] = [player(i + 1, n, joined=f"2026-07-05T14:03:2{i}+00:00") for i, n in enumerate(raw)]
        d["social_games"], d["social_appearances"] = [], []
        backup, _ = run_convert(d)
        return [p["name"] for p in backup["players"]]

    def test_nfc(self):
        self.assertEqual(self.names("Zo\u0065\u0301"), ["Zo\u00e9"])

    def test_trim_and_collapse_inner_whitespace(self):
        self.assertEqual(self.names("  Ottoline \t Bramwell\u00a0\u00a0Jr  "), ["Ottoline Bramwell Jr"])

    def test_case_is_kept(self):
        self.assertEqual(self.names("kAZIMIR"), ["kAZIMIR"])

    def test_duplicate_ignoring_case_is_an_error_naming_both_ids(self):
        msg = self.error_of({**small_dump(), "social_players": [player(1, "Ottoline"), player(2, " OTTOLINE ")]})
        self.assertIn("p-1", msg)
        self.assertIn("p-2", msg)
        self.assertIn("same name", msg)

    def test_duplicate_after_normalisation_is_an_error(self):
        self.assertIn("same name", self.error_of(
            {**small_dump(), "social_players": [player(1, "Zo\u00e9"), player(2, "Zoe\u0301")]}))

    def test_blank_name(self):
        self.assertIn("blank name", self.error_of(
            {**small_dump(), "social_players": [player(1, " \t "), player(2, "B")]}))

    def test_name_too_long(self):
        d = {**small_dump(), "social_players": [player(1, "x" * 61), player(2, "B")]}
        self.assertIn("longer than 60", self.error_of(d))
        d["social_players"][0]["name"] = "x" * 60
        run_convert(d)

    def test_length_counts_utf16_units(self):
        d = {**small_dump(), "social_players": [player(1, "\U0001F600" * 31), player(2, "B")]}
        self.assertIn("longer than 60", self.error_of(d))

    def test_parity_with_kotlin_doc_examples(self):
        self.assertEqual(convert.normalise_name("Sam  Smith"), "Sam Smith")
        self.assertEqual(convert.normalise_name("\u00a0Sam\u2003\tSmith\n"), "Sam Smith")
        self.assertEqual(convert.normalise_name("e\u0301"), "\u00e9")


class StartingMuTest(Base):
    def test_default_is_25_point_0(self):
        backup, _ = run_convert(small_dump())
        self.assertEqual([p["startingMu"] for p in backup["players"]], [25.0, 25.0])
        self.assertIn('"startingMu": 25.0,', convert.render(backup))

    def test_flag_value(self):
        backup, _ = run_convert(small_dump(), default_mu=30)
        self.assertIn('"startingMu": 30.0,', convert.render(backup))

    def test_override_file_wins_for_named_players(self):
        backup, _ = run_convert(small_dump(), mu_overrides={"p-2": 100 / 3})
        self.assertEqual({p["id"]: p["startingMu"] for p in backup["players"]},
                         {"p-1": 25.0, "p-2": 33.333333333333336})
        self.assertIn('"startingMu": 33.333333333333336,', convert.render(backup))

    def test_override_for_unknown_player(self):
        self.assertIn("p-9", self.error_of(small_dump(), mu_overrides={"p-9": 20.0}))

    def test_out_of_range_and_not_a_number(self):
        self.assertIn("between 0 and 50", self.error_of(small_dump(), default_mu=51))
        self.assertIn("between 0 and 50", self.error_of(small_dump(), default_mu=-1))
        self.assertIn("must be a number", self.error_of(small_dump(), default_mu=float("nan")))

    def test_override_file_read_from_disk(self):
        with tempfile.TemporaryDirectory() as d:
            path = os.path.join(d, "mus.json")
            Path(path).write_text(json.dumps({"p-1": 20, "p-2": 30.5}))
            self.assertEqual(convert.load_mu_overrides(path), {"p-1": 20.0, "p-2": 30.5})
            for bad in ('{"p-1": "20"}', "[1]", "nope"):
                Path(path).write_text(bad)
                with self.assertRaises(convert.ConvertError):
                    convert.load_mu_overrides(path)


class GamesTest(Base):
    def test_winner_and_team_mapping(self):
        d = small_dump()
        d["social_games"] = [game(1, winner="a"), game(2, winner="b", played="2026-05-15"),
                             game(3, winner="draw", played="2026-05-16")]
        d["social_appearances"] += [app(2, 1, "a"), app(2, 2, "b"), app(3, 1, "a"), app(3, 2, "b")]
        backup, _ = run_convert(d)
        self.assertEqual([g["winner"] for g in backup["games"]], ["bibs", "nonBibs", "draw"])
        first = backup["games"][0]
        self.assertEqual(first["bibs"], [{"player": "p-1", "goals": 0}])
        self.assertEqual(first["nonBibs"], [{"player": "p-2", "goals": 0}])

    def test_null_score_null_selection_null_goals(self):
        g = run_convert(small_dump())[0]["games"][0]
        self.assertIsNone(g["score"])
        self.assertEqual(g["selection"], "unknown")
        self.assertEqual([p["goals"] for p in g["bibs"] + g["nonBibs"]], [0, 0])

    def test_score_selection_and_source_carried(self):
        d = small_dump()
        d["social_games"] = [game(1, winner="b", score=(2, 4), selection="manual", source="app")]
        g = run_convert(d)[0]["games"][0]
        self.assertEqual(g["score"], {"bibs": 2, "nonBibs": 4})
        self.assertEqual((g["selection"], g["source"]), ("manual", "app"))
        self.assertEqual(g["winner"], "nonBibs")

    def test_a_score_that_contradicts_the_recorded_winner_is_left_out(self):
        # The web's recorded winner is the truth; a score that says otherwise is dropped.
        shapes = [
            ("a", (1, 3), "the score says team b won"),
            ("b", (2, 0), "the score says team a won"),
            ("a", (2, 2), "the score says draw, the result says a win"),
            ("b", (0, 0), "a 0-0 where a side won"),
            ("draw", (3, 1), "a win where the result says draw"),
            ("draw", (0, 4), "a win for b where the result says draw"),
        ]
        for winner, score, why in shapes:
            with self.subTest(why=why):
                d = small_dump()
                d["social_games"] = [game(1, winner=winner, score=score)]
                d["social_appearances"] = [app(1, 1, "a", score[0]), app(1, 2, "b", score[1])]
                backup, report = run_convert(d)
                g = backup["games"][0]
                self.assertIsNone(g["score"])
                self.assertEqual(g["winner"], {"a": "bibs", "b": "nonBibs", "draw": "draw"}[winner])
                # The scorers stay: the phone shows them under "Score not recorded".
                self.assertEqual([p["goals"] for p in g["bibs"] + g["nonBibs"]], list(score))
                self.assertEqual(len(report["dropped"]), 1)
                self.assertIn("doesn't match its recorded winner", report["dropped"][0])

    def test_a_contradicting_game_that_is_skipped_is_reported_as_skipped_only(self):
        d = small_dump()
        d["social_games"] = [game(1, winner="a", score=(1, 3)), game(2, played="2026-05-21")]
        d["social_appearances"] = [app(2, 1, "a"), app(2, 2, "b")]  # game 1 has no line-up
        backup, report = run_convert(d)
        self.assertEqual([g["id"] for g in backup["games"]], ["g-2"])
        self.assertEqual(report["dropped"], [])
        self.assertTrue(any("g-1" in line and "no players" in line for line in report["skipped"]))
        with tempfile.TemporaryDirectory() as tmp:
            dump = os.path.join(tmp, "dump.json")
            Path(dump).write_text(json.dumps(d), encoding="utf-8")
            code, err = self.cli([dump, os.path.join(tmp, "out.json"), "--zone", ZONE, "--exported-at", EXPORTED_AT])
            self.assertEqual(code, 0, err)
            self.assertNotIn("Left out the score of", err)
            self.assertIn("Left out 0 score(s)", err)

    def test_a_score_that_matches_the_recorded_winner_is_kept(self):
        for winner, score in [("a", (3, 1)), ("b", (0, 2)), ("draw", (2, 2)), ("draw", (0, 0))]:
            with self.subTest(winner=winner, score=score):
                d = small_dump()
                d["social_games"] = [game(1, winner=winner, score=score)]
                backup, report = run_convert(d)
                self.assertEqual(backup["games"][0]["score"], {"bibs": score[0], "nonBibs": score[1]})
                self.assertEqual(report["dropped"], [])

    def test_the_shared_score_and_winner_rules(self):
        """shared-rules.json: pairs the phone refuses, which the converter must never write."""
        letters = {"bibs": "a", "nonBibs": "b", "draw": "draw"}
        rules = shared_rules()
        for case in rules["scoreContradictsWinner"]:
            with self.subTest(case=case):
                d = small_dump()
                d["social_games"] = [game(1, winner=letters[case["winner"]], score=(case["bibs"], case["nonBibs"]))]
                self.assertIsNone(run_convert(d)[0]["games"][0]["score"])
        for case in rules["scoreMatchesWinner"]:
            with self.subTest(case=case):
                d = small_dump()
                d["social_games"] = [game(1, winner=letters[case["winner"]], score=(case["bibs"], case["nonBibs"]))]
                self.assertEqual(run_convert(d)[0]["games"][0]["score"], {"bibs": case["bibs"], "nonBibs": case["nonBibs"]})

    def test_zero_zero_score_is_a_score(self):
        d = small_dump()
        d["social_games"] = [game(1, winner="draw", score=(0, 0))]
        self.assertEqual(run_convert(d)[0]["games"][0]["score"], {"bibs": 0, "nonBibs": 0})

    def test_selection_column_missing_means_unknown(self):
        d = small_dump()
        del d["social_games"][0]["selection"]
        self.assertEqual(run_convert(d)[0]["games"][0]["selection"], "unknown")

    def test_players_within_a_side_sorted_by_id(self):
        d = small_dump()
        d["social_players"] += [player(3, "Zephyra"), player(4, "Kazimir")]
        d["social_appearances"] = [app(1, 4, "a"), app(1, 2, "a"), app(1, 3, "b"), app(1, 1, "b")]
        g = run_convert(d)[0]["games"][0]
        self.assertEqual([p["player"] for p in g["bibs"]], ["p-2", "p-4"])
        self.assertEqual([p["player"] for p in g["nonBibs"]], ["p-1", "p-3"])

    def test_replay_order_and_player_order(self):
        d = small_dump()
        d["social_players"] = [player(1, "A", joined="2026-08-01T00:00:00+00:00"),
                               player(2, "B", joined="2026-07-01T00:00:00+00:00")]
        d["social_games"] = [game(1, played="2026-06-02"), game(2, played="2026-06-01")]
        d["social_appearances"] += [app(2, 1, "a"), app(2, 2, "b")]
        backup, _ = run_convert(d)
        self.assertEqual([g["id"] for g in backup["games"]], ["g-2", "g-1"])
        self.assertEqual([p["id"] for p in backup["players"]], ["p-2", "p-1"])

    def test_player_with_no_games_and_inactive_player_kept(self):
        d = small_dump()
        d["social_players"].append(player(3, "Hyacinth", active=False))
        backup, _ = run_convert(d)
        self.assertEqual(len(backup["players"]), 3)
        self.assertFalse(backup["players"][2]["active"])


class SkipTest(Base):
    """Bad rows are skipped and reported by game id and date only."""

    def with_second_game(self, **game_kw):
        d = small_dump()
        d["social_games"].append(game(2, played="2026-06-01", **game_kw))
        d["social_appearances"] += [app(2, 1, "a"), app(2, 2, "b")]
        return d

    def assert_skipped(self, d, phrase):
        backup, report = run_convert(d)
        self.assertEqual([g["id"] for g in backup["games"]], ["g-1"])
        self.assertEqual(len(report["skipped"]), 1, report["skipped"])
        line = report["skipped"][0]
        self.assertIn("2026-06-01", line)
        self.assertIn("g-2", line)
        self.assertIn(phrase, line)
        return line

    def test_pending_game(self):
        self.assert_skipped(self.with_second_game(status="pending", winner=None), "pending")

    def test_final_game_without_winner(self):
        self.assert_skipped(self.with_second_game(winner=None), "no winner")

    def test_only_one_score_null(self):
        self.assert_skipped(self.with_second_game(score=(3, None)), "only one side's score")
        self.assert_skipped(self.with_second_game(score=(None, 3)), "only one side's score")

    def test_empty_side(self):
        d = self.with_second_game()
        d["social_appearances"].pop()
        self.assert_skipped(d, "no players")
        d = self.with_second_game()
        d["social_appearances"] = d["social_appearances"][:2]  # game 2 has nobody
        self.assert_skipped(d, "no players")

    def test_appearance_of_unknown_player_is_skipped_and_game_kept(self):
        d = small_dump()
        d["social_players"].append(player(3, "Zephyra"))
        d["social_appearances"] += [app(1, 3, "a"), app(1, 9, "b")]
        backup, report = run_convert(d)
        self.assertEqual(len(backup["games"][0]["nonBibs"]), 1)
        self.assertEqual(len(report["skipped"]), 1)
        self.assertIn("p-9", report["skipped"][0])
        self.assertIn("g-1", report["skipped"][0])

    def test_unknown_player_emptying_a_side_skips_the_game_too(self):
        d = self.with_second_game()
        d["social_appearances"][-1]["player_id"] = "p-9"
        backup, report = run_convert(d)
        self.assertEqual([g["id"] for g in backup["games"]], ["g-1"])
        self.assertEqual(len(report["skipped"]), 2)
        self.assertTrue(any("p-9" in x for x in report["skipped"]))
        self.assertTrue(any("g-2" in x and "no players" in x for x in report["skipped"]))

    def test_appearance_of_unknown_game_is_skipped(self):
        d = small_dump()
        d["social_appearances"].append(app(7, 1, "a"))
        backup, report = run_convert(d)
        self.assertEqual(len(backup["games"]), 1)
        self.assertEqual(len(report["skipped"]), 1)
        self.assertIn("g-7", report["skipped"][0])

    def test_pending_game_with_odd_lineup_is_still_fine(self):
        d = self.with_second_game(status="pending", winner=None)
        d["social_appearances"].append(app(2, 1, "x"))
        self.assert_skipped(d, "pending")

    def test_skip_lines_reach_stderr_and_conversion_succeeds(self):
        with tempfile.TemporaryDirectory() as d:
            if convert.inside_git_repo(d):
                self.skipTest("temp folder is inside a git repo")
            src, out = os.path.join(d, "in.json"), os.path.join(d, "out.json")
            Path(src).write_text(json.dumps(self.with_second_game(winner=None)))
            code, err = self.cli([src, out, "--zone", ZONE])
            self.assertEqual(code, 0, err)
            self.assertIn("Skipped the game on 2026-06-01 (id g-2)", err)
            self.assertTrue(os.path.exists(out))

    def test_skip_lines_do_not_dump_rows_or_notes(self):
        d = self.with_second_game(winner=None)
        d["social_players"][0]["seed_note"] = "SECRET-NOTE"
        _, report = run_convert(d)
        self.assertNotIn("SECRET-NOTE", " ".join(report["skipped"]))


class ErrorTest(Base):
    def test_unknown_winner_code(self):
        d = small_dump()
        d["social_games"][0]["winner"] = "c"
        self.assertIn("winner", self.error_of(d))

    def test_score_out_of_range(self):
        for bad in (-1, 100):
            d = small_dump()
            d["social_games"][0]["score_a"], d["social_games"][0]["score_b"] = bad, 1
            self.assertIn("score outside 0-99", self.error_of(d))

    def test_goals_out_of_range(self):
        for bad in (-1, 100):
            d = small_dump()
            d["social_appearances"][0]["goals"] = bad
            msg = self.error_of(d)
            self.assertIn("goals outside 0-99", msg)
            self.assertIn("p-1", msg)

    def test_non_integer_goals(self):
        for bad in (1.5, "3", True):
            d = small_dump()
            d["social_appearances"][0]["goals"] = bad
            self.assertIn("wrong kind", self.error_of(d))

    def test_player_twice_in_a_game(self):
        d = small_dump()
        d["social_appearances"].append(app(1, 1, "b"))
        self.assertIn("lists player p-1 twice", self.error_of(d))

    def test_bad_team_code_selection_status_source(self):
        for mutate, word in ((lambda d: d["social_appearances"][0].update(team="c"), "team 'c'"),
                             (lambda d: d["social_games"][0].update(selection="magic"), "selection"),
                             (lambda d: d["social_games"][0].update(status="abandoned"), "status"),
                             (lambda d: d["social_games"][0].update(source="robot"), "source")):
            d = small_dump()
            mutate(d)
            self.assertIn(word, self.error_of(d))

    def test_no_players(self):
        d = small_dump()
        d["social_players"], d["social_games"], d["social_appearances"] = [], [], []
        self.assertIn("no players", self.error_of(d))

    def test_duplicate_ids(self):
        d = small_dump()
        d["social_players"].append(player(1, "Other"))
        self.assertIn("Player p-1 appears twice", self.error_of(d))
        d = small_dump()
        d["social_games"].append(game(1, played="2026-06-01"))
        self.assertIn("Game g-1 appears twice", self.error_of(d))

    def test_bad_id_characters_or_length(self):
        for bad in ("has space", "x" * 65, "", "caf\u00e9"):
            d = small_dump()
            d["social_players"][0]["id"] = bad
            self.assertIn("id the phone would refuse", self.error_of(d))
        d = small_dump()
        d["social_games"][0]["id"] = "bad id!"
        self.assertIn("id the phone would refuse", self.error_of(d))
        d = small_dump()
        d["social_players"][0]["id"] = "x" * 64  # exactly the limit is fine
        d["social_appearances"][0]["player_id"] = "x" * 64
        run_convert(d)

    def test_dates_in_the_future(self):
        cases = [("social_games", "played_at", "2027-03-01", "in the future"),
                 ("social_games", "created_at", "2027-03-01T10:00:00+00:00", "in the future"),
                 ("social_players", "joined_at", "2030-01-01T00:00:00+00:00", "in the future")]
        for table, key, value, phrase in cases:
            d = small_dump()
            d[table][0][key] = value
            self.assertIn(phrase, self.error_of(d))

    def test_early_dates_are_allowed_as_on_the_phone(self):
        d = small_dump()
        d["social_games"][0]["played_at"] = "1999-12-31"
        d["social_games"][0]["created_at"] = "1999-12-31T18:00:00+00:00"
        d["social_players"][0]["joined_at"] = "1970-01-01T00:00:00+00:00"
        backup, _ = run_convert(d)
        self.assertTrue(any(g["playedAt"].startswith("1999-12-31") for g in backup["games"]))

    def test_tomorrow_is_allowed(self):
        d = small_dump()
        d["social_games"][0]["played_at"] = "2027-01-02"
        d["social_games"][0]["created_at"] = "2027-01-01T10:00:00+00:00"
        run_convert(d)

    def test_malformed_dates(self):
        for key, value, phrase in (("played_at", "14/05/2026", "played_at"), ("created_at", "yesterday", "created_at"),
                                   ("played_at", "2026-02-30", "not a real date")):
            d = small_dump()
            d["social_games"][0][key] = value
            self.assertIn(phrase, self.error_of(d))

    def test_missing_table_or_field(self):
        d = small_dump()
        del d["social_games"]
        self.assertIn("social_games", self.error_of(d))
        d = small_dump()
        del d["social_players"][0]["active"]
        self.assertIn("'active'", self.error_of(d))

    def test_too_many_players_in_a_game(self):
        d = small_dump()
        d["social_players"] = [player(i, f"Name{i}") for i in range(1, 66)]
        d["social_appearances"] = [app(1, i, "a" if i % 2 else "b") for i in range(1, 66)]
        self.assertIn("more than 64 players", self.error_of(d))

    def test_errors_do_not_dump_rows(self):
        d = small_dump()
        d["social_games"][0]["winner"] = "c"
        d["social_players"][0]["seed_note"] = "SECRET-NOTE"
        msg = self.error_of(d)
        self.assertNotIn("SECRET-NOTE", msg)
        self.assertNotIn("{", msg)

    def test_failure_writes_no_output_files_and_names_the_game(self):
        with tempfile.TemporaryDirectory() as d:
            src, out = os.path.join(d, "in.json"), os.path.join(d, "out.json")
            bad = small_dump()
            bad["social_games"][0]["winner"] = "c"
            Path(src).write_text(json.dumps(bad))
            code, err = self.cli([src, out, "--zone", ZONE])
            self.assertEqual(code, 1)
            self.assertEqual(os.listdir(d), ["in.json"])
            self.assertIn("No output file was written", err)
            self.assertIn("2026-05-14", err)
            self.assertIn("g-1", err)

    def test_name_collision_writes_nothing(self):
        with tempfile.TemporaryDirectory() as d:
            src, out = os.path.join(d, "in.json"), os.path.join(d, "out.json")
            bad = small_dump()
            bad["social_players"][1]["name"] = "ottoline"
            Path(src).write_text(json.dumps(bad))
            code, err = self.cli([src, out, "--zone", ZONE])
            self.assertEqual(code, 1)
            self.assertEqual(os.listdir(d), ["in.json"])

    def test_unreadable_dump(self):
        with tempfile.TemporaryDirectory() as d:
            src = os.path.join(d, "in.json")
            Path(src).write_text("not json")
            code, err = self.cli([src, os.path.join(d, "o.json"), "--zone", ZONE])
            self.assertEqual(code, 1)
            self.assertIn("Can't read the dump", err)


class GuardTest(Base):
    def make_repo(self, d):
        repo = Path(d) / "repo"
        (repo / ".git").mkdir(parents=True)
        return repo

    def test_input_inside_a_git_repo_is_refused(self):
        with tempfile.TemporaryDirectory() as d:
            repo = self.make_repo(d)
            src = repo / "dump.json"
            src.write_text(json.dumps(small_dump()))
            out = Path(d) / "out.json"
            code, err = self.cli([str(src), str(out), "--zone", ZONE])
            self.assertEqual(code, 1)
            self.assertIn("inside a git repository", err)
            self.assertFalse(out.exists())

    def test_output_inside_a_git_repo_is_refused(self):
        with tempfile.TemporaryDirectory() as d:
            repo = self.make_repo(d)
            src = Path(d) / "in.json"
            src.write_text(json.dumps(small_dump()))
            code, err = self.cli([str(src), str(repo / "out.json"), "--zone", ZONE])
            self.assertEqual(code, 1)
            self.assertFalse((repo / "out.json").exists())
            self.assertFalse((repo / "reference-tallies.json").exists())
            self.assertIn("output file", err)

    def test_test_flag_does_not_unlock_other_repo_paths(self):
        with tempfile.TemporaryDirectory() as d:
            repo = self.make_repo(d)
            src = repo / "dump.json"
            src.write_text(json.dumps(small_dump()))
            code, _ = self.cli([str(src), str(Path(d) / "o.json"), "--zone", ZONE, "--test"])
            self.assertEqual(code, 1)

    def test_git_file_counts_as_a_repo(self):
        with tempfile.TemporaryDirectory() as d:
            (Path(d) / ".git").write_text("gitdir: elsewhere")
            self.assertTrue(convert.inside_git_repo(Path(d) / "sub" / "x.json"))

    def test_paths_outside_any_repo_are_fine(self):
        with tempfile.TemporaryDirectory() as d:
            if convert.inside_git_repo(d):
                self.skipTest("temp folder is inside a git repo")
            src, out = os.path.join(d, "in.json"), os.path.join(d, "out.json")
            Path(src).write_text(json.dumps(small_dump()))
            code, err = self.cli([src, out, "--zone", ZONE])
            self.assertEqual(code, 0, err)
            self.assertTrue(os.path.exists(out))

    def test_testdata_input_needs_the_test_flag_when_in_a_repo(self):
        if not convert.inside_git_repo(TESTDATA):
            self.skipTest("not in a git checkout")
        with tempfile.TemporaryDirectory() as d:
            code, err = self.cli([str(TESTDATA / "web-dump-invented.json"), os.path.join(d, "o.json"), "--zone", ZONE])
            self.assertEqual(code, 1)
            self.assertIn("inside a git repository", err)

    def test_test_flag_allows_testdata_output(self):
        if not convert.inside_git_repo(TESTDATA):
            self.skipTest("not in a git checkout")
        convert.check_path_allowed(TESTDATA / "anything.json", "output", True)
        with self.assertRaises(convert.ConvertError):
            convert.check_path_allowed(HERE / "anything.json", "output", True)
        with self.assertRaises(convert.ConvertError):
            convert.check_path_allowed(TESTDATA / "anything.json", "output", False)


class DeterminismTest(Base):
    def run_twice(self, dump_path):
        outs = []
        with tempfile.TemporaryDirectory() as d:
            if convert.inside_git_repo(d):
                self.skipTest("temp folder is inside a git repo")
            for n in (1, 2):
                sub = os.path.join(d, str(n))
                os.mkdir(sub)
                out = os.path.join(sub, "out.json")
                code, err = self.cli([str(dump_path), out, "--zone", ZONE, "--test", "--exported-at", EXPORTED_AT])
                self.assertEqual(code, 0, err)
                outs.append((Path(out).read_bytes(), Path(sub, "reference-tallies.json").read_bytes()))
        return outs

    def test_two_runs_give_identical_bytes(self):
        a, b = self.run_twice(TESTDATA / "web-dump-invented.json")
        self.assertEqual(a, b)
        self.assertTrue(a[0].endswith(b"}\n") and a[1].endswith(b"}\n"))

    def test_input_order_does_not_matter(self):
        dump = invented()
        shuffled = copy.deepcopy(dump)
        for k in ("social_players", "social_games", "social_appearances"):
            shuffled[k].reverse()
        self.assertEqual(convert.render(run_convert(dump)[0]), convert.render(run_convert(shuffled)[0]))

    def test_only_exported_at_differs(self):
        p, g, _ = convert.convert(invented(), ZONE, NOW)
        a = convert.render(convert.build_backup(p, g, "2027-01-01T18:30:05.120Z"))
        b = convert.render(convert.build_backup(p, g, "2027-01-01T18:31:00.000Z"))
        self.assertEqual([i for i, (x, y) in enumerate(zip(a.splitlines(), b.splitlines())) if x != y], [3])

    def test_bad_exported_at_flag(self):
        with tempfile.TemporaryDirectory() as d:
            code, _ = self.cli([str(TESTDATA / "web-dump-invented.json"), os.path.join(d, "o.json"),
                                "--zone", ZONE, "--test", "--exported-at", "now"])
            self.assertEqual(code, 1)


if __name__ == "__main__":
    unittest.main()
