"""What an act changes in the user aggregate.

Pure logic on dicts — no I/O. How many marks the act is worth is decided before,
by src.domain.marks, because that needs the action's window. This applies them
together with the flat token flow, the energy penalty and the log line.
src.domain.acting runs a whole act for both the web API and the CLI.
"""
from dataclasses import dataclass, field
from datetime import datetime

from src.domain import journey
from src.domain.economy import BASE_MAX_TOKENS
from src.domain.agenda import is_action_in_agenda
from src.domain.skills import aggregate_bonuses


# every act costs the journey this much hp, unless it fills a slot of the
# day's agenda (src.domain.agenda.pick_slot)
ENERGY_PENALTY_OUT_OF_AGENDA = 1


class ActError(Exception):
    """Raised when the act cannot proceed (missing/deleted action)."""


@dataclass
class ActOutcome:
    marks: int
    log_content: str
    token_cost: int
    energy_penalty: int
    in_agenda: bool
    token_gain: int = 0
    tokens_wasted: int = 0
    # points and extra tokens paid for filling a slot of the agenda (v / vv)
    agenda_points: int = 0
    agenda_tokens: int = 0
    window_marks: int = 0
    log_only: bool = False
    # energy ran out on this act and the journey went back to stage 1
    journey_reset: bool = False
    bonuses: dict = field(default_factory=dict)
    # what the act changed, for taking it back when its log is deleted
    undo: dict = field(default_factory=dict)


def apply_act(
    data: dict,
    action_id: str,
    *,
    marks: int,
    option_label: str,
    note: str = "",
    today_agenda_labels: set[str] | None = None,
    in_agenda_extra: bool = False,
    token_cost_lookup=None,
    token_gain_lookup=None,
    skill_nodes_by_id: dict | None = None,
    energy_penalty: int = ENERGY_PENALTY_OUT_OF_AGENDA,
    log_only: bool = False,
    token_cost: int | None = None,
    agenda_points: int = 0,
    agenda_tokens: int = 0,
) -> ActOutcome:
    """Apply the act in place on `data`.

    Mutations:
      - data['actions'][action_id]: value (executions), score (marks earned on it)
      - data['marks']: the user's total marks, unless the action is `log_only`
      - data['metadata']: tokens (earned or spent), energy (penalty); when the
        energy runs out, the journey restarts (src.domain.journey.fail)

    A log action is leisure: it is logged, not trained. Its marks stay on the
    action row and never reach the profile's total or any attribute, which is
    what keeps watching a film out of progression while the ledger still has it.

    Productivity actions release a flat `token_gain` per execution, whatever the
    tier and even at 0 marks. Leisure actions charge `token_cost`: the price of
    the chosen tier when the host passes one (src.domain.marks.token_cost), the
    action's flat cost otherwise. Earning is capped at `metadata['max_tokens']`;
    whatever would go past the cap is reported as `tokens_wasted` and dropped.

    An act that fills a slot of the agenda comes with `energy_penalty=0` and
    the `agenda_points` it pays, added to the points (`build_points`).
    """
    action = (data.get("actions") or {}).get(action_id)
    if not action or action.get("deleted"):
        raise ActError(f"action {action_id} not found")

    metadata = data.setdefault("metadata", {})
    marks = max(0, int(marks))

    action["value"] = float(action.get("value", 0) or 0) + 1
    action["score"] = float(action.get("score", 0) or 0) + marks
    if not log_only:
        data["marks"] = int(data.get("marks", 0) or 0) + marks

    bonuses = aggregate_bonuses(set(data.get("skills") or []), skill_nodes_by_id or {})

    def _hydrate(field_name: str, lookup) -> int:
        stored = action.get(field_name)
        if not stored and lookup:
            stored = lookup(action.get("name", "")) or 0
            if stored > 0:
                action[field_name] = stored
        return int(stored or 0)

    if token_cost is None:
        token_cost = _hydrate("token_cost", token_cost_lookup)
    token_gain = _hydrate("token_gain", token_gain_lookup)
    extra_tokens = max(0, int(agenda_tokens or 0))
    total_gain = token_gain + extra_tokens

    tokens = int(metadata.get("tokens", 0) or 0)
    tokens_wasted = 0
    if token_cost > 0:
        tokens -= token_cost          # may go negative: spending is not gated here
    if total_gain > 0:
        cap = int(metadata.get("max_tokens", BASE_MAX_TOKENS) or BASE_MAX_TOKENS) + int(bonuses.get("max_tokens", 0) or 0)
        room = max(0, cap - tokens)
        tokens_wasted = max(0, total_gain - room)
        tokens += total_gain - tokens_wasted
    if token_cost > 0 or total_gain > 0:
        metadata["tokens"] = tokens

    if agenda_points > 0:
        metadata["build_points"] = int(metadata.get("build_points", 0) or 0) + agenda_points

    in_agenda = is_action_in_agenda(
        action_id,
        action.get("name", ""),
        data.get("attributes") or {},
        today_agenda_labels or set(),
    ) or bool(in_agenda_extra)
    applied_energy_penalty = 0
    journey_reset = False
    if energy_penalty > 0:
        cur = int(metadata.get("energy", 0) or 0)
        metadata["energy"] = max(0, cur - energy_penalty)
        applied_energy_penalty = energy_penalty
        if metadata["energy"] <= 0:
            max_energy = journey.BASE_MAX_ENERGY + int(bonuses.get("max_energy", 0) or 0)
            journey.fail(metadata, datetime.now(), max_energy)
            journey_reset = True

    head = f"{action.get('name', '')} [{option_label}]"
    note = (note or "").strip()
    log_content = f"{head} : {note}" if note else head

    return ActOutcome(
        marks=marks,
        log_content=log_content,
        token_cost=token_cost,
        token_gain=total_gain,
        tokens_wasted=tokens_wasted,
        agenda_points=max(0, agenda_points),
        agenda_tokens=extra_tokens,
        energy_penalty=applied_energy_penalty,
        in_agenda=in_agenda,
        log_only=log_only,
        journey_reset=journey_reset,
        bonuses=bonuses,
    )
