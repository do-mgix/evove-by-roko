"""Pure parsers converting ~/journal plain-text files into structured JSON.

No DB or I/O side effects inside the parsers: each takes raw text (and optional
year) and returns clean JSON-serializable dicts. `parse_journal_repo(root)`
reads all known files in a ~/journal directory and returns a list of
`{doc_key, title, category, payload}` entries ready to be stored in `journal_docs`.
"""
from __future__ import annotations

import re
from datetime import date
from pathlib import Path


# ---------- active data (activedata26, data25, data24) ----------

_DAY_HEADER = re.compile(
    r"^(?:(?P<seq>\d{1,3})\s+)?"
    r"(?:(?P<wd>mo|tu|we|th|fr|sa|su)\s+)?"
    r"(?P<ddmm>\d{4})"
    r"(?:\s+(?P<wake>\S+))?"
    r"(?:\s+(?P<sleep>\S+))?\s*$",
    re.IGNORECASE,
)

_PERIOD_LINE = re.compile(r"^(mo|ev|ni)\s+(.+)$", re.IGNORECASE)


def _ddmm_to_iso(ddmm: str, year: int, *, prev_date: date | None = None) -> str | None:
    if len(ddmm) != 4 or not ddmm.isdigit():
        return None
    d, m = int(ddmm[:2]), int(ddmm[2:])
    if not (1 <= m <= 12 and 1 <= d <= 31):
        return None
    try:
        cand = date(year, m, d)
    except ValueError:
        return None
    # Handle month-rollover typos in manual logs (e.g. 3011 -> 0111..0811 -> 0912)
    if prev_date is not None and cand < prev_date:
        if prev_date.month == m and d < prev_date.day and m < 12:
            try:
                cand = date(year, m + 1, d)
            except ValueError:
                pass
        elif prev_date.month - m >= 1 and d >= prev_date.day - 28:
            try:
                cand2 = date(year, prev_date.month, d)
                if cand2 >= prev_date:
                    cand = cand2
                elif prev_date.month < 12:
                    cand = date(year, prev_date.month + 1, d)
            except ValueError:
                pass
    return cand.isoformat()


def parse_active_data(text: str, year: int = 2026) -> dict:
    """Parse activedata26 / data25 / data24 into a list of day records (newest first)."""
    days: list[dict] = []
    cur: dict | None = None
    prev_dt: date | None = None

    for raw in text.splitlines():
        stripped = raw.strip()
        if not stripped or stripped.startswith(("<<<<<<<", "=======", ">>>>>>>")):
            continue
        indent = len(raw) - len(raw.lstrip(" \t"))
        m = _DAY_HEADER.match(stripped)
        if m and indent <= 2 and not stripped.lower().startswith(("mo ", "ev ", "ni ")):
            ddmm = m.group("ddmm")
            # guard against matching a 4-digit bus number inside a day (e.g. "2110")
            d, mo = int(ddmm[:2]), int(ddmm[2:])
            if 1 <= d <= 31 and 1 <= mo <= 12:
                iso = _ddmm_to_iso(ddmm, year, prev_date=prev_dt)
                if iso:
                    prev_dt = date.fromisoformat(iso)
                cur = {
                    "seq": int(m.group("seq")) if m.group("seq") else None,
                    "weekday": (m.group("wd") or "").lower() or None,
                    "date_raw": ddmm,
                    "date": iso,
                    "wake": m.group("wake"),
                    "sleep": m.group("sleep"),
                    "items": [],
                    "summary": None,
                }
                days.append(cur)
                continue

        if cur is None:
            continue

        if stripped.lower().startswith("em resumo"):
            parts = stripped.split(",", 1)
            cur["summary"] = parts[1].strip() if len(parts) > 1 else stripped
            continue

        pm = _PERIOD_LINE.match(stripped)
        if pm:
            cur["items"].append({
                "period": pm.group(1).lower(),
                "text": pm.group(2).strip(),
                "notes": [],
            })
            continue

        # sub-bullet or continuation line under the previous item
        clean = stripped.lstrip("-—• ").strip()
        if cur["items"] and (stripped.startswith(("-", "—")) or indent >= 2):
            cur["items"][-1]["notes"].append(clean)
        else:
            cur["items"].append({"period": None, "text": clean, "notes": []})

    days.reverse()
    return {"kind": "active_data", "year": year, "items": days}


# ---------- journal26 ----------

_JOURNAL_DATE = re.compile(
    r"^(segunda|terça|terca|quarta|quinta|sexta|sábado|sabado|domingo)\b.*$",
    re.IGNORECASE,
)


def parse_journal_entries(text: str) -> dict:
    """Parse ~/journal/journal26 into dated free-form reflections (newest first)."""
    entries: list[dict] = []
    heading: str | None = None
    buf: list[str] = []

    def flush():
        nonlocal heading, buf
        body = "\n".join(buf).strip()
        if heading or body:
            entries.append({"heading": heading or "entrada", "body": body})
        heading = None
        buf = []

    for raw in text.splitlines():
        s = raw.strip()
        if s.startswith(("<<<<<<<", "=======", ">>>>>>>")):
            continue
        if _JOURNAL_DATE.match(s) and len(s) <= 64:
            flush()
            heading = s
        else:
            buf.append(raw.rstrip())
    flush()
    entries.reverse()
    return {"kind": "journal", "items": entries}


# ---------- token-history ----------

_TOKEN_LINE = re.compile(r"^([a-zA-ZÀ-ÿ0-9*\- ]+?)(?:\s+([+-]\d+[a-z]?))?(?:\s+([+-]\d+[a-z]?))?(?:\s*\[(.*)\])?$")
_BAL_LINE = re.compile(r"^[.,]\s*(-?\d+)\s*([a-z]?)(?:\s*\[(.*)\])?$", re.IGNORECASE)


def parse_token_history(text: str, year: int = 2026) -> dict:
    """Parse ~/journal/token-history into daily ledgers (newest first)."""
    days: list[dict] = []
    cur: dict | None = None
    prev_dt: date | None = None

    for raw in text.splitlines():
        s = raw.strip()
        if not s or s.startswith(("<<<<<<<", "=======", ">>>>>>>")):
            continue
        if re.match(r"^\d{4}$", s):
            iso = _ddmm_to_iso(s, year, prev_date=prev_dt)
            if iso:
                prev_dt = date.fromisoformat(iso)
            cur = {
                "date_raw": s,
                "date": iso,
                "entries": [],
                "balances": [],
            }
            days.append(cur)
            continue
        if cur is None:
            continue
        bm = _BAL_LINE.match(s)
        if bm:
            cur["balances"].append({
                "value": int(bm.group(1)),
                "unit": (bm.group(2) or "t").lower(),
                "note": (bm.group(3) or "").strip() or None,
            })
            continue
        if s.startswith(("+", "-")):
            cur["entries"].append({"action": "diário", "delta": s, "raw": s})
            continue
        m = _TOKEN_LINE.match(s)
        if m:
            act = m.group(1).strip()
            deltas = " ".join(x for x in (m.group(2), m.group(3)) if x)
            note = (m.group(4) or "").strip() or None
            cur["entries"].append({
                "action": act,
                "delta": deltas or None,
                "note": note,
                "raw": s,
            })
        else:
            cur["entries"].append({"action": s, "delta": None, "raw": s})

    days.reverse()
    return {"kind": "token_history", "year": year, "items": days}


# ---------- agenda ----------

_AGENDA_SLOT = re.compile(r"^(\d{4})\s*-\s*(\d{4})\s*:\s*(.+)$")
_AGENDA_BLOCKS = {"SEG SEX", "SAB", "DOM", "FOLGA", "TEMAS", "ENTRETENIMENTO"}


def parse_agenda_file(text: str) -> dict:
    """Parse ~/journal/agenda into structured schedule blocks, themes, and entertainment rotation."""
    blocks: dict[str, list[dict]] = {}
    temas: list[dict] = []
    entretenimento: list[str] = []
    section: str | None = None

    for raw in text.splitlines():
        s = raw.strip()
        if not s:
            continue
        upper = s.upper()
        if upper in _AGENDA_BLOCKS:
            section = upper
            if section in ("SEG SEX", "SAB", "DOM", "FOLGA"):
                blocks.setdefault(section, [])
            continue
        if section in ("SEG SEX", "SAB", "DOM", "FOLGA"):
            m = _AGENDA_SLOT.match(s)
            if m:
                start, end, body = m.group(1), m.group(2), m.group(3)
                parts = [p.strip() for p in body.split("-") if p.strip()]
                blocks[section].append({"start": start, "end": end, "items": parts, "raw": body.strip()})
        elif section == "TEMAS":
            toks = s.split(None, 1)
            temas.append({"day": toks[0].upper(), "text": toks[1].strip() if len(toks) > 1 else ""})
        elif section == "ENTRETENIMENTO":
            entretenimento.append(s)

    items = []
    for blk, slots in blocks.items():
        for sl in slots:
            items.append({"group": blk, "start": sl["start"], "end": sl["end"], "label": " · ".join(sl["items"]), "parts": sl["items"]})
    return {
        "kind": "agenda",
        "blocks": blocks,
        "temas": temas,
        "entretenimento": entretenimento,
        "items": items,
    }


# ---------- lua (lunar cycles) ----------

_LUA_LINE = re.compile(r"^(.+?)\s*-\s*(\d+)\s*Luas?\s*-\s*(\d{1,2})/(\d{1,2})(?:/(\d{2,4}))?$", re.IGNORECASE)


def parse_lua(text: str, year: int = 2026) -> dict:
    """Parse ~/journal/lua into lunar cycle definitions."""
    items: list[dict] = []
    for raw in text.splitlines():
        s = raw.strip()
        if not s:
            continue
        m = _LUA_LINE.match(s)
        if m:
            title = m.group(1).strip()
            moons = max(1, int(m.group(2)))
            d, mo = int(m.group(3)), int(m.group(4))
            y = int(m.group(5)) if m.group(5) else year
            if y < 100:
                y += 2000
            try:
                due = date(y, mo, d).isoformat()
            except ValueError:
                due = date(year, 12, 31).isoformat()
            low = title.lower()
            kind = "agenda" if "agenda" in low else "entertainment" if "entretenimento" in low else "custom"
            items.append({"title": title, "moons": moons, "due_date": due, "kind": kind})
        else:
            items.append({"title": s, "moons": 1, "due_date": date(year, 12, 31).isoformat(), "kind": "custom"})
    return {"kind": "lua", "items": items}


# ---------- special-agenda ----------

def parse_special_agenda(text: str, year: int = 2026) -> dict:
    """Parse ~/journal/special-agenda into compromissos and vagas."""
    section: str | None = None
    compromissos: list[dict] = []
    vagas: list[dict] = []
    for raw in text.splitlines():
        s = raw.strip()
        if not s:
            continue
        u = s.upper()
        if u in ("COMPROMISSOS", "VAGAS"):
            section = u
            continue
        if section == "COMPROMISSOS":
            dates = [(_ddmm_to_iso(d, year) or d) for d in re.findall(r"\b(\d{4})\b", s)
                     if 1 <= int(d[:2]) <= 31 and 1 <= int(d[2:]) <= 12]
            compromissos.append({
                "title": s.rstrip("| ").strip(),
                "dates": dates,
                "date": dates[0] if dates else None,
            })
        elif section == "VAGAS":
            m = re.match(r"^(\d{4})\s+(.+?)\s+(ESPERA|FEITO|PRIMEIRO CONTATO|RECUSADO|ENTREVISTA)$", s, re.IGNORECASE)
            if m:
                vagas.append({
                    "date": _ddmm_to_iso(m.group(1), year) or m.group(1),
                    "company": m.group(2).strip(),
                    "status": m.group(3).upper(),
                })
            else:
                vagas.append({"date": None, "company": s, "status": "ABERTA"})
    items = (
        [{"type": "compromisso", "title": c["title"], "meta": c["date"] or ""} for c in compromissos]
        + [{"type": "vaga", "title": v["company"], "meta": f"{v['status']} · {v['date'] or ''}".strip(" ·")} for v in vagas]
    )
    return {"kind": "special_agenda", "compromissos": compromissos, "vagas": vagas, "items": items}


# ---------- conselho ----------

def parse_conselho(text: str) -> dict:
    """Parse ~/journal/conselho into checklist items to review on next agenda cycle."""
    items: list[dict] = []
    cur: dict | None = None
    for raw in text.splitlines():
        s = raw.strip()
        if not s:
            continue
        m = re.match(r"^\[([xX ]?)\]\s*(.+?)(?:\s*-\s*(ESPERA|APROVADO|FEITO|DESCARTADO))?$", s, re.IGNORECASE)
        if m:
            cur = {
                "done": m.group(1).lower() == "x" or (m.group(3) or "").upper() == "FEITO",
                "title": m.group(2).strip(),
                "status": (m.group(3) or "ESPERA").upper(),
                "text": "",
            }
            items.append(cur)
        elif cur is not None:
            cur["text"] = (cur["text"] + " " + s).strip() if cur["text"] else s
        else:
            items.append({"done": False, "title": s, "status": "ESPERA", "text": ""})
    return {"kind": "conselho", "items": items}


# ---------- sonho ----------

def parse_sonho(text: str) -> dict:
    """Parse ~/journal/sonho into titled dream entries."""
    items: list[dict] = []
    blocks = re.split(r"\n\s*\n", text.strip())
    for blk in blocks:
        lines = [l.strip() for l in blk.splitlines() if l.strip()]
        if not lines:
            continue
        title = lines[0]
        body = "\n".join(lines[1:]).strip()
        items.append({"title": title, "text": body})
    items.reverse()
    return {"kind": "sonho", "items": items}


# ---------- sectioned docs (dieta, treino, banho, metas, projetos, norma, escrita, roupas, etc.) ----------

def parse_sections(text: str, kind: str = "sections") -> dict:
    """Generic parser for heading + indented/grouped line files (dieta, treino, banho, metas, projetos, etc.)."""
    sections: list[dict] = []
    cur: dict | None = None
    lines = text.splitlines()

    for idx, raw in enumerate(lines):
        s = raw.strip()
        if not s:
            continue
        indent = len(raw) - len(raw.lstrip(" \t"))
        # A heading is unindented, uppercase-heavy, or ends with ':'
        is_heading = (
            indent == 0
            and (
                s.endswith(":")
                or (len(s) <= 42 and s == s.upper() and not re.match(r"^\d+[xX]\d+", s) and not re.match(r"^\d+\s*-", s))
                or (":" in s and s.split(":", 1)[0].strip().isupper() and len(s.split(":", 1)[0].strip()) <= 20 and not s.split(":", 1)[1].strip())
            )
        )
        if is_heading and not (cur and cur["title"] == s.rstrip(":")):
            cur = {"title": s.rstrip(":").strip(), "lines": []}
            sections.append(cur)
        else:
            if cur is None:
                cur = {"title": "geral", "lines": []}
                sections.append(cur)
            cur["lines"].append(s)

    items = [{"title": sec["title"], "lines": sec["lines"], "text": "\n".join(sec["lines"])} for sec in sections]
    return {"kind": kind, "items": items}


# ---------- repository-wide importer ----------

def parse_journal_repo(root: Path, year: int = 2026) -> list[dict]:
    """Read all supported files in `root` (~/journal) and convert them to JSON docs."""
    root = Path(root)
    docs: list[dict] = []

    def _read(name: str) -> str | None:
        p = root / name
        if not p.is_file():
            return None
        return p.read_text(encoding="utf-8", errors="replace")

    specs = [
        ("activedata26", "activedata26", "Active Data 26", "registros", lambda t: parse_active_data(t, 2026)),
        ("data25", "data25", "Active Data 25", "registros", lambda t: parse_active_data(t, 2025)),
        ("data24", "data24", "Active Data 24", "registros", lambda t: parse_active_data(t, 2024)),
        ("journal26", "journal26", "Journal 26", "registros", parse_journal_entries),
        ("token-history", "token_history", "Token History", "registros", lambda t: parse_token_history(t, year)),
        ("agenda", "agenda", "Agenda (Texto)", "rotina", parse_agenda_file),
        ("lua", "lua", "Luas", "rotina", lambda t: parse_lua(t, year)),
        ("special-agenda", "special_agenda", "Special Agenda", "rotina", lambda t: parse_special_agenda(t, year)),
        ("dieta", "dieta", "Dieta", "rotina", lambda t: parse_sections(t, "dieta")),
        ("treino", "treino", "Treino", "rotina", lambda t: parse_sections(t, "treino")),
        ("banho", "banho", "Banho & Rotina", "rotina", lambda t: parse_sections(t, "banho")),
        ("escrita", "escrita", "Escrita", "rotina", lambda t: parse_sections(t, "escrita")),
        ("roupas", "roupas", "Roupas", "rotina", lambda t: parse_sections(t, "roupas")),
        ("conselho", "conselho", "Conselho", "notas", parse_conselho),
        ("sonho", "sonho", "Sonhos", "notas", parse_sonho),
        ("metas", "metas", "Metas", "sistema", lambda t: parse_sections(t, "metas")),
        ("projetos", "projetos", "Projetos (Texto)", "sistema", lambda t: parse_sections(t, "projetos")),
        ("norma", "norma", "Normas", "sistema", lambda t: parse_sections(t, "norma")),
        ("estrutura", "estrutura", "Estrutura", "sistema", lambda t: parse_sections(t, "estrutura")),
        ("termos", "termos", "Termos", "sistema", lambda t: parse_sections(t, "termos")),
        ("cost", "cost", "Custos", "sistema", lambda t: parse_sections(t, "cost")),
        ("state", "state", "State", "sistema", lambda t: parse_sections(t, "state")),
        ("fixed-state", "fixed_state", "Fixed State", "sistema", lambda t: parse_sections(t, "fixed_state")),
        ("item-consider", "item_consider", "Item Consider", "sistema", lambda t: parse_sections(t, "item_consider")),
    ]

    for filename, doc_key, title, category, fn in specs:
        raw = _read(filename)
        if raw is None or not raw.strip():
            continue
        payload = fn(raw)
        docs.append({
            "doc_key": doc_key,
            "title": title,
            "category": category,
            "payload": payload,
            "item_count": len(payload.get("items") or []),
        })

    return docs
