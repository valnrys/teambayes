#!/usr/bin/env python3
"""Reference ratings for the web-import contract test, from openskill 6.2.0.

Usage (from anywhere, same environment as generate.py):
    tools/fixtures/.venv/bin/python tools/fixtures/generate_webimport.py

Replays the games in tools/webimport/testdata/expected-backup.json (the converter's
output for the invented dump) in file order, which is the order the phone replays them
(playedAt, createdAt, id). Every player starts at mu 25, sigma 25/3, whatever
`startingMu` says, exactly as the engine does. Rules match generate.py / README.md:
ThurstoneMostellerFull, tau 25/300, per-game beta (25/6)*sqrt(n/2) with n the number
of players in that game, ranks [0,1] (bibs won), [1,0] (non-bibs won) or [0,0] (draw),
scores never used.

Writes app/src/test/resources/fixtures/webimport-replay.json. Deterministic: no
randomness, no timestamps. Compare with the tolerance rule in README.md.
"""
import json
import math
import sys
from importlib.metadata import version
from pathlib import Path

import openskill.models.weng_lin.thurstone_mosteller_full as tmf
from openskill.models import ThurstoneMostellerFull

# Same refusals as generate.py: the values depend on both.
if sys.version_info < (3, 14):
    raise SystemExit("generate_webimport.py needs Python >= 3.14 (see tools/fixtures/README.md)")
if not tmf.__file__.endswith(".py"):
    raise SystemExit("openskill is a compiled build (" + tmf.__file__ + "); install the "
                     "pure-Python one: pip install --no-binary openskill (see README)")

ROOT = Path(__file__).resolve().parents[2]
SOURCE = ROOT / "tools/webimport/testdata/expected-backup.json"
OUT = ROOT / "app/src/test/resources/fixtures/webimport-replay.json"
GENERATOR = "tools/fixtures/generate_webimport.py"

MU0, SIGMA0, TAU0 = 25.0, 25.0 / 3.0, 25.0 / 300.0
RANKS = {"bibs": [0, 1], "nonBibs": [1, 0], "draw": [0, 0]}

_models = {}


def beta_for(n):
    return (25.0 / 6.0) * math.sqrt(n / 2)


def model(n):
    if n not in _models:
        _models[n] = ThurstoneMostellerFull(mu=MU0, sigma=SIGMA0, tau=TAU0, beta=beta_for(n))
    return _models[n]


def main():
    backup = json.loads(SOURCE.read_text(encoding="utf-8"))
    ratings = {p["id"]: (MU0, SIGMA0) for p in backup["players"]}
    played = {pid: 0 for pid in ratings}
    games_out = []
    for g in backup["games"]:
        ids = [[a["player"] for a in g["bibs"]], [a["player"] for a in g["nonBibs"]]]
        n = len(ids[0]) + len(ids[1])
        m = model(n)
        teams = [[m.rating(mu=ratings[i][0], sigma=ratings[i][1]) for i in side] for side in ids]
        result = m.rate(teams, ranks=RANKS[g["winner"]])
        for side, new in zip(ids, result):
            for i, r in zip(side, new):
                ratings[i] = (r.mu, r.sigma)
                played[i] += 1
        games_out.append({"id": g["id"], "n": n, "beta": beta_for(n), "winner": g["winner"],
                          "teams": ids})
    doc = {
        "meta": {
            "openskill": version("openskill"),
            "seed": 0,
            "generator": GENERATOR,
            "file": OUT.name,
            "description": "Final mu and sigma after replaying the invented web-import dump "
                           "(tools/webimport/testdata/expected-backup.json) from mu 25, sigma 25/3.",
        },
        "games": games_out,
        "players": [{"id": p["id"], "games": played[p["id"]], "mu": ratings[p["id"]][0],
                     "sigma": ratings[p["id"]][1]} for p in backup["players"]],
    }
    OUT.parent.mkdir(parents=True, exist_ok=True)
    with open(OUT, "w", encoding="utf-8", newline="\n") as f:
        json.dump(doc, f, indent=2)
        f.write("\n")
    print(f"wrote {OUT.relative_to(ROOT)}: {len(games_out)} games, {len(doc['players'])} players")


if __name__ == "__main__":
    main()
