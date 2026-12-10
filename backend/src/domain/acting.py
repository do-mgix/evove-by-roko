"""One act, end to end — the same for the web API and the CLI.

Picks the action's tiers (the base's, for a patch), reads its marks window,
decides the marks, applies the act to the user aggregate and saves it, records
the mark event, then moves the default graph and the patch's own attributes.

A log action — leisure, `action_templates.log_only` — stops after the mark
event: it feeds no attribute, not even through a patch, and its marks stay on
the action row instead of reaching the profile's total.
"""
from __future__ import annotations

from datetime import datetime, timedelta

from src.domain.act import ENERGY_PENALTY_OUT_OF_AGENDA, ActError, ActOutcome, apply_act
from src.domain.contributions import apply_action_contributions, apply_patch_attributes
from src.domain.marks import DEFAULT_TIERS, MARK_WINDOW_HOURS, MARKS_PER_WINDOW, marks_for, options, tier_costs, token_cost
from src.domain.user_attributes import engine_name
from src.infrastructure import repos
from src.infrastructure.static_data import skill_nodes_by_id


def engine_action_id(action_id: str, action: dict) -> str:
    """The window an act counts against: the base's, for a patch — otherwise two
    patches of one action would each get their own 5 marks."""
    return action.get("base_action_id") or action_id


def tiers_for(data: dict, action: dict, templates: dict | None = None) -> dict:
    return _meta(data, action, templates).get("tiers") or DEFAULT_TIERS


def _meta(data: dict, action: dict, templates: dict | None = None) -> dict:
    """The catalog template behind an action — a patch's is its base's."""
    templates = repos.load_action_templates() if templates is None else templates
    return templates.get(engine_name(data.get("actions") or {}, action)) or {}


def _window(username: str, action_id: str, action: dict, now: datetime) -> list[dict]:
    since = now - timedelta(hours=MARK_WINDOW_HOURS)
    return repos.load_mark_window(username, engine_action_id(action_id, action), since)


def _action(data: dict, action_id: str) -> dict:
    action = (data.get("actions") or {}).get(action_id)
    if not action or action.get("deleted"):
        raise ActError(f"action {action_id} not found")
    return action


def window_state(username: str, data: dict, action_id: str, now: datetime | None = None) -> dict:
    """Marks the action already earned in the current window, and its tiers."""
    action = _action(data, action_id)
    events = _window(username, action_id, action, now or datetime.now())
    return {
        "window_marks": sum(int(e["marks"]) for e in events),
        "limit": MARKS_PER_WINDOW,
        "hours": MARK_WINDOW_HOURS,
        "options": options(tiers_for(data, action)),
    }


def perform_act(username: str, data: dict, action_id: str, option, note: str = "", *,
                today_labels: set[str], in_agenda_extra: bool = False, save,
                energy_penalty: int = ENERGY_PENALTY_OUT_OF_AGENDA, agenda_points: int = 0,
                agenda_tokens: int = 0) -> ActOutcome:
    """Run one act. `save(data)` persists the aggregate — each host has its own.
    An act filling a slot of the agenda passes no `energy_penalty` and the
    `agenda_points` it pays. Raises MarkError for an invalid tier before
    anything changes."""
    action = _action(data, action_id)
    now = datetime.now()
    meta = _meta(data, action)
    tiers = meta.get("tiers") or DEFAULT_TIERS
    log_only = bool(meta.get("log_only"))
    decided = marks_for(tiers, option, _window(username, action_id, action, now))

    outcome = apply_act(
        data, action_id,
        marks=decided["marks"],
        log_only=log_only,
        option_label=options(tiers)[int(option)]["label"],
        note=note,
        today_agenda_labels=today_labels,
        in_agenda_extra=in_agenda_extra,
        token_cost_lookup=repos.lookup_token_cost,
        token_gain_lookup=repos.lookup_token_gain,
        skill_nodes_by_id=skill_nodes_by_id(),
        energy_penalty=energy_penalty,
        agenda_points=agenda_points,
        agenda_tokens=agenda_tokens,
        # a leisure action that prices its tiers charges the chosen one
        token_cost=token_cost(tiers, option, 0) if tier_costs(tiers) else None,
    )
    outcome.window_marks = decided["window_marks"]
    save(data)

    engine_id = engine_action_id(action_id, action)
    event_id = repos.record_mark_event(username, engine_id, action_id, now, int(option), decided["amount"], decided["marks"])
    outcome.undo = {
        "action_id": action_id,
        "mark_event_id": event_id,
        "marks": outcome.marks,
        "log_only": log_only,
        "tokens": (outcome.token_gain - outcome.tokens_wasted) - outcome.token_cost,
        # an act that emptied the hp restarted the journey: that is not undone
        "energy": 0 if outcome.journey_reset else outcome.energy_penalty,
        "points": outcome.agenda_points,
        "leaves": {},
        "custom": {},
    }
    if log_only:
        return outcome
    gains = apply_action_contributions(username, engine_name(data.get("actions") or {}, action), decided["marks"], now)
    outcome.undo["leaves"] = {str(k): v for k, v in gains.items()}
    if action.get("base_action_id"):
        custom = apply_patch_attributes(username, action_id, decided["marks"], now)
        outcome.undo["custom"] = {str(k): v for k, v in custom.items()}
    return outcome
