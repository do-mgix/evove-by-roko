"""The two currencies, and what moves them.

Tokens are scarce: an act releases 1 to 4 and a profile holds at most
BASE_MAX_TOKENS (skills raise it a little). They pay for what keeps the journey
going — the recoveries — and leisure actions spend them.

Their scale is the plain-text ledger's (~/journal/token-history) divided by
five: work, a project or a course +2, writing +2 to +3, cooking +3, a chore
+1; music or light reading 1, an episode 3, a film 2 to 4, a game 2 to 8.
Leisure prices its tiers (src.domain.marks.token_cost), so the longer evening
costs more, as the ledger charged it.

Points are abundant: gains run from 50 to 2000. They buy actions in the shop,
equipment for the journey and anything that is only for show. They are what the
database still calls `build_points`.

Pure constants; the modules that move a currency import them from here.
"""

from datetime import date, timedelta

BASE_MAX_TOKENS = 25

# what a profile starts with, to fill its first shop
INITIAL_POINTS = 5000

# paid by the journey for every day survived, at every point and checkpoint
POINTS_PER_DAY = 100

# a finished to-do: so much per action in it, within the bounds of any gain
TODO_POINTS_PER_ACTION = 100
MIN_GAIN = 50
MAX_GAIN = 2000


# a slot of the day's agenda filled by its act:
# - same day, outside the slot (`v`): AGENDA_POINTS + AGENDA_TOKENS_DAY (non-leisure)
# - inside the slot or grace (`vv`): AGENDA_POINTS_ON_TIME + AGENDA_TOKENS_ON_TIME (non-leisure)
AGENDA_POINTS = MIN_GAIN
AGENDA_POINTS_ON_TIME = 100
AGENDA_TOKENS_DAY = 1
AGENDA_TOKENS_ON_TIME = 2

# a completed lunar cycle (~/journal/lua)
CYCLE_POINTS = 100
DAYS_PER_MOON = 29.53


def agenda_rewards(on_time: bool, is_leisure: bool = False) -> tuple[int, int]:
    """Return (points, extra_tokens) for filling an agenda slot.

    `vv` (on time) pays more than `v` (same day). Extra tokens apply to
    non-leisure duties so scheduled leisure does not become a token generator.
    """
    points = AGENDA_POINTS_ON_TIME if on_time else AGENDA_POINTS
    if is_leisure:
        return points, 0
    tokens = AGENDA_TOKENS_ON_TIME if on_time else AGENDA_TOKENS_DAY
    return points, tokens


def next_moon_due(from_date: date, moons: int) -> date:
    """Advance a cycle's due date by `moons` synodic lunar cycles (~29.53 days each)."""
    m = max(1, int(moons or 1))
    return from_date + timedelta(days=round(m * DAYS_PER_MOON))


def todo_reward(actions: int) -> int:
    """Points for completing a to-do holding `actions` actions. Late or not, the
    same: the deadline only shows."""
    return max(MIN_GAIN, min(MAX_GAIN, TODO_POINTS_PER_ACTION * max(1, int(actions))))
