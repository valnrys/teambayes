# Bringing the web version's history onto the phone

`convert.py` turns a dump of the original web version's football tables into a
TeamBayes backup file. Restore that file on the phone and the group's real
players and games are there. It runs on your laptop, reads one file, writes two,
and touches no database.

## What you need

- Python 3.9 or newer (`python3 --version`). Nothing to install.
- `psql` and the web database's connection string.

## 1. Export the three tables

Run this once, in a terminal on your laptop. It reads from the web version's
database and writes one file. It changes nothing in the database.

First put the database's connection string (from your database provider's
dashboard) in a variable for this terminal session only. Type it at the prompt
rather than saving it in a file, and never put it in the repo:

```sh
read -rs WEB_DATABASE_URL && export WEB_DATABASE_URL   # paste it, press Enter; nothing is shown
```

Then run:

```sh
mkdir -p ~/teambayes-private
psql "$WEB_DATABASE_URL" -At -c "
  select json_build_object(
    'social_players',     (select coalesce(json_agg(p), '[]'::json) from social_players p),
    'social_games',       (select coalesce(json_agg(g), '[]'::json) from social_games g),
    'social_appearances', (select coalesce(json_agg(a), '[]'::json) from social_appearances a)
  )" > ~/teambayes-private/web-dump.json
```

Quick check that it worked: the file should start with `{"social_players"` and
be a few kilobytes at least. An empty file or an error message means the query
or the connection failed; fix that before going on.

**Keep the dump in `~/teambayes-private/`, never inside the repo.** It has real
names. The converter refuses any input or output path inside a git repository,
and `.gitignore` blocks `web-dump*.json`, `web-import*.json`,
`teambayes-backup*.json` and `reference-tallies*.json` anywhere in the repo as a
second net, so a slip can't end up in a commit.
The same goes for the two files the converter writes: keep them there too.

## 2. Convert

From the repo root:

```sh
python3 -I tools/webimport/convert.py \
  ~/teambayes-private/web-dump.json \
  ~/teambayes-private/teambayes-backup.json \
  --zone Europe/London
```

`--zone` is where the games were played. The web stored only a date, so each
game becomes **noon that day** in that zone (summer time handled).

It writes two files next to each other:

- `teambayes-backup.json`: restore this on the phone.
- `reference-tallies.json`: each player's games, wins, draws, losses, goals and
  last five results, worked out from the dump the web's way. It's for checking
  the phone afterwards. Never commit it.

Optional: `--starting-mu 25` (the default; a number from 0 to 50) and
`--starting-mu-file mus.json` (a JSON object of player id to number, to give
chosen players a different starting value).

If something is wrong with the dump the converter says so in plain English,
names the game (date and id) or player (id), and writes nothing. Fix it in the
web version and export again, or send the message to whoever maintains this.

## 3. Read the summary

The converter prints to the terminal (stderr):

- **Counts**: players and games converted, first and last game date.
- **`Skipped` lines**: rows the phone can't use, each by date and id only: pending
  games, finished games with no winner, games where only one side's score is
  filled in, games with an empty team, and line-ups naming a player or game
  that isn't in the dump. These are left out, not fatal.
- **`Left out the score` lines**: games whose recorded score says a different result
  from the web's recorded winner (a 1-3 marked as a win for team a, say). The winner
  is kept, since it's what the web's rankings counted, and the score is left out, so
  the phone shows "Score not recorded" with any scorers. The summary counts them.
- **`Nudged` lines**: two games on the same day that the web stored within the
  same millisecond; the later one is moved by 1 ms so they replay in the web's order.
- **The table** of games / won / drawn / lost / goals per player. Compare it with
  the web version's Rankings page. Played-game counts will be your web counts
  minus the skipped games.

## 4. Before you restore on the phone

Check these first. Restoring **replaces everything** on the phone it is done on.

1. **Counts.** The players and games in the summary should equal the web
   version's, minus the games listed as skipped. If a skip surprises you, stop
   and look at that game on the web version.
2. **The table.** Pick three or four players, including one who has left, and
   compare their games / won / drawn / lost / goals with the web version's
   Rankings page.
3. **Dates.** Look at the first and last game dates. Each game is noon on its
   day, so a game can't land on the wrong day, but a wrong `--zone` shifts the
   clock time.
4. **Try it on an emulator (or a spare phone) first**, not your real phone.

Then restore: copy `teambayes-backup.json` onto the device, open
**Players → Back up & restore → Restore**, pick the file and confirm. The phone
checks the whole file before changing anything; if it refuses, it says why and
nothing changes. A game waiting to be finished on the phone blocks a restore, so
finish or discard it first. The phone keeps a safety copy of what was there, so
you can undo.

After restoring, open Rankings and compare games, W-D-L, goals and last five
with `reference-tallies.json`. They should match exactly. Then do the same on
your real phone.

## What will and won't match

- **Will match exactly:** games played, wins, draws, losses, goals, and recent form.
- **Won't match: Skill numbers.** The phone rates players with a different model
  (everyone imported starts at the same value, 25), so its Skill numbers will not
  equal the web version's, and close players may swap places. Don't use Skill to
  check the import.
- Imported games are marked as imported. Their scores (and who picked the teams)
  weren't recorded on the web, so the phone shows "Score not recorded" for them.
  The winner is kept. Missing goals count as 0.

## Developing this

Tests use an invented dump in `testdata/` (made-up names only, about 30 games and
14 players, shaped like the real data: mostly games with no score or goals, a few
with them, draws, uneven teams, a player who left, a player who appears once, two
games on one day, a late joiner, and every kind of row the converter skips):

```sh
python3 -I -m unittest discover -s tools/webimport
```

To regenerate the expected files after an intended change, from the repo root:

```sh
python3 -I tools/webimport/convert.py tools/webimport/testdata/web-dump-invented.json \
  tools/webimport/testdata/expected-backup.json --zone Europe/London --test \
  --exported-at 2027-01-01T18:30:05.120Z
mv tools/webimport/testdata/reference-tallies.json tools/webimport/testdata/expected-reference-tallies.json
cp tools/webimport/testdata/expected-backup.json tools/webimport/testdata/expected-reference-tallies.json \
  app/src/test/resources/backup/
tools/fixtures/.venv/bin/python tools/fixtures/generate_webimport.py
```

`testdata/shared-rules.json` lists names, ids and numbers that the converter and the
phone's backup reader must both refuse (or both accept). Both sides' tests read it, so
the rules can't drift apart quietly. If a rule changes, change it here and copy the file
to `app/src/test/resources/backup/`; a Python test checks the copy is identical.

(`--test` lets the tool read and write under `tools/webimport/testdata/` only.)
The last line needs the environment in `tools/fixtures/README.md`. It writes the
openskill reference ratings to `app/src/test/resources/fixtures/webimport-replay.json`.

The phone side of the contract is `WebImportContractTest` (run with
`./gradlew test`): it reads the copy of the converter's output, replays it and
compares every player with the openskill file (to 1e-9) and the tallies (exactly).
A Python test fails if the copies under `app/src/test/resources/backup/` ever differ
from `testdata/`.
