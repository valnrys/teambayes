# Bringing the web version's history onto the phone

`convert.py` turns a dump of the original web version's football tables into a
TeamBayes backup file. Restore that file on the phone and the group's real
players and games are there. It runs on your laptop, reads one file, writes two,
and touches no database.

## What you need

- Python 3.9 or newer (`python3 --version`). Nothing to install.
- `psql` and the web database's connection string.

## 1. Export the three tables

Run this once. Replace the placeholder with the connection string from your
database dashboard. Don't paste the real string anywhere that gets committed.

```sh
mkdir -p ~/teambayes-private
psql "$WEB_DATABASE_URL" -At -c "
  select json_build_object(
    'social_players',     (select coalesce(json_agg(p), '[]'::json) from social_players p),
    'social_games',       (select coalesce(json_agg(g), '[]'::json) from social_games g),
    'social_appearances', (select coalesce(json_agg(a), '[]'::json) from social_appearances a)
  )" > ~/teambayes-private/web-dump.json
```

**Keep the dump in `~/teambayes-private/`, never inside the repo.** It has real
names. The converter refuses any input or output path inside a git repository,
so a slip can't end up in a commit.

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
- **`Nudged` lines**: two games on the same day that the web stored within the
  same millisecond; the later one is moved by 1 ms so they replay in the web's order.
- **The table** of games / won / drawn / lost / goals per player. Compare it with
  the web version's Rankings page. Played-game counts will be your web counts
  minus the skipped games.

## 4. Restore on the phone

**Try it on an emulator first.** Copy `teambayes-backup.json` onto the device,
then **Players → Back up & restore → Restore**, pick the file and confirm. It
replaces everything on that device, and keeps a safety copy so it can be undone.
On the emulator, check Rankings against `reference-tallies.json` (games, W-D-L,
goals, last five), then do the same on your real phone.

## What will and won't match

- **Will match exactly:** games played, wins, draws, losses, goals, and recent form.
- **Won't match: Skill numbers.** They'll read **lower than on the web version,
  roughly 40 to 80 points**, and a few close players may swap places. The phone uses
  a slightly different rating model. Don't use Skill to check the import.
- Imported games are marked as imported. Their scores (and who picked the teams)
  weren't recorded on the web, so the phone shows "Score not recorded" for them.
  The winner is kept. Missing goals count as 0.

## Developing this

Tests use an invented dump in `testdata/` (made-up names only):

```sh
python3 -I -m unittest discover -s tools/webimport
```

To regenerate the expected files after an intended change:

```sh
python3 -I tools/webimport/convert.py tools/webimport/testdata/web-dump-invented.json \
  tools/webimport/testdata/expected-backup.json --zone Europe/London --test --exported-at 2027-01-01T18:30:05.120Z
```

(`--test` lets the tool read and write under `tools/webimport/testdata/` only.
Write to `testdata/expected-backup.json` and rename the `reference-tallies.json`
beside it to `expected-reference-tallies.json`.)

The phone's reference ratings for the same invented games come from
`tools/fixtures/generate_webimport.py` (needs the environment described in
`tools/fixtures/README.md`; it writes
`app/src/test/resources/fixtures/webimport-replay.json`).
