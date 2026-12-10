"""Agenda matching rules, and the day's schedule.

Pure helpers — no I/O. Hosts (web/CLI) load agenda items from their
preferred storage and pass normalized labels here.
"""

DAY_NAMES = ("SEG", "TER", "QUA", "QUI", "SEX", "SAB", "DOM")
OFF_DAY = "FOLGA"
VALID_DAYS = ("*",) + DAY_NAMES + (OFF_DAY,)

# Leisure actions that match a generic "ENTRETENIMENTO" / "LAZER" schedule slot
ENTERTAINMENT_LABELS = frozenset({"ENTRETENIMENTO", "LAZER"})
ENTERTAINMENT_ACTIONS = frozenset({"SÉRIE", "FILME", "JOGOS", "VÍDEO", "MÚSICA", "LEITURA"})


def slot_mark(agenda_item: str | None, on_time: bool) -> str | None:
    """The journal's mark for an act: 'vv' when inside its slot (or grace),
    'v' when it filled a slot on the same day, None when outside the agenda."""
    if not agenda_item:
        return None
    return "vv" if on_time else "v"


def normalize(label: str) -> str:
    return " ".join(str(label or "").strip().upper().split())


def collect_labels(items, day_name=None, iso_date=None) -> set[str]:
    """Return the set of normalized labels for items matching the given day.

    An item matches when:
      - it has `date == iso_date`, or
      - it has `day == "*"`, or
      - it has `day == day_name`.

    Pass either `iso_date` or `day_name` (or both).
    """
    out = set()
    for it in items or []:
        item_date = it.get("date")
        item_day = it.get("day")
        match = False
        if iso_date and item_date == iso_date:
            match = True
        elif item_day == "*":
            match = True
        elif day_name and item_day == day_name:
            match = True
        if match:
            label = normalize(it.get("label"))
            if label:
                out.add(label)
    return out


def is_action_in_agenda(action_id: str, action_name: str, attributes: dict, labels: set[str]) -> bool:
    """True if action belongs to today's agenda.

    Match by:
      1. Action name directly in labels.
      2. Any attribute whose name is in labels has this action_id in its
         related_actions.
    """
    name_norm = normalize(action_name)
    if not name_norm:
        return False
    if name_norm in labels:
        return True
    for attr in (attributes or {}).values():
        attr_label = normalize(attr.get("name"))
        if attr_label and attr_label in labels and action_id in (attr.get("related_actions") or []):
            return True
    return False


def leaves_for_labels(
    labels: set[str],
    nodes_by_name: dict[str, list[str]],
    children: dict[str, list],
) -> set[str]:
    """Leaves under every attribute whose name matches one of today's labels.

    Any attribute can be scheduled — "Musculatura" covers every strength move.
    Several attributes may share a display name (there are three "Mobilidade");
    a label matching several takes the union of all their subtrees.

    Args:
      labels: already normalized labels.
      nodes_by_name: {NORMALIZED_NAME: [node_key, ...]}.
      children: {parent_key: [(child_key, weight), ...]} from the graph.
    """
    out: set[str] = set()
    seen: set[str] = set()

    def descend(key: str) -> None:
        if key in seen:           # the graph shares nodes; visit each once
            return
        seen.add(key)
        kids = children.get(key, [])
        if not kids:
            out.add(key)
            return
        for child_key, _w in kids:
            descend(child_key)

    for label in labels:
        for node_key in nodes_by_name.get(label, []):
            descend(node_key)
    return out


# ---------- the day's schedule ----------
#
# An item with a time is a slot of the day, as in ~/journal/agenda
# ("1100-1720 : TRABALHO"). The first act it names that day fills it: that act
# costs the journey no energy and pays AGENDA_POINTS (src.domain.economy). An
# act inside the slot — or up to GRACE_MINUTES after it ends — is on time, and
# its log carries the mark of it.

GRACE_MINUTES = 30


def items_on(items, iso_date: str, day_name: str, *, day_off: bool = False) -> list[dict]:
    """The items of one day — dated that day, of its weekday, or of every day —
    by start time, the ones without a time last.

    When `day_off` is True and the user has FOLGA slots defined, FOLGA slots
    replace the weekday/'*' recurring schedule while dated events for that date
    still appear.
    """
    items = items or []
    has_folga = day_off and any(not it.get("date") and it.get("day") == OFF_DAY for it in items)
    if has_folga:
        out = [it for it in items
               if it.get("date") == iso_date or (not it.get("date") and it.get("day") == OFF_DAY)]
    else:
        out = [it for it in items
               if it.get("date") == iso_date or (not it.get("date") and it.get("day") in ("*", day_name))]
    return sorted(out, key=lambda it: (minutes(it.get("start")) is None, minutes(it.get("start")) or 0, str(it.get("id"))))


def minutes(hhmm) -> int | None:
    """"0730", "07:30" or "730" as minutes after midnight; None when not a time."""
    digits = "".join(ch for ch in str(hhmm or "") if ch.isdigit())
    if not 3 <= len(digits) <= 4:
        return None
    h, m = int(digits[:-2]), int(digits[-2:])
    if h > 24 or m > 59:
        return None
    return h * 60 + m


def window(item: dict) -> tuple[int, int] | None:
    """The minutes an act counts as on time in: from the start to the end plus
    the grace. A slot past midnight ends the next day; one with no end is a
    moment, and only the grace follows it. None for an item with no time."""
    start = minutes(item.get("start"))
    if start is None:
        return None
    end = minutes(item.get("end"))
    if end is None:
        end = start
    elif end < start:
        end += 24 * 60
    return start, end + GRACE_MINUTES


def is_on_time(item: dict, at_minutes: int) -> bool:
    w = window(item)
    if w is None:
        return False
    start, end = w
    return start <= at_minutes <= end or start <= at_minutes + 24 * 60 <= end


def pick_slot(items: list[dict], taken: set[str], at_minutes: int) -> tuple[dict | None, bool]:
    """Which of the day's matching `items` an act fills, and whether on time:
    a free one whose window holds the moment, else the free one whose start is
    nearest. `taken` are the ids already filled that day."""
    free = [it for it in items if str(it.get("id")) not in taken]
    timely = [it for it in free if is_on_time(it, at_minutes)]
    if timely:
        return timely[0], True
    if not free:
        return None, False

    def distance(it):
        start = minutes(it.get("start"))
        return abs(start - at_minutes) if start is not None else 24 * 60

    return min(free, key=distance), False


def slot_state(item: dict, log: dict | None, at_minutes: int) -> str:
    """What a slot is at a moment of its day: `done`, `now` (its window is
    open), `missed` (closed with nothing in it) or `later`."""
    if log is not None:
        return "done"
    if is_on_time(item, at_minutes):
        return "now"
    w = window(item)
    if w is not None and at_minutes > w[1] and w[1] < 24 * 60:
        return "missed"
    return "later"
