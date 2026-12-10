"""Import a ~/journal repository into Evove's database for a user.

    python scripts/import_journal.py <username> [<journal_dir>] [--dry-run] [--no-sync]

What it does:
1. Parses every file in ~/journal (activedata26, data25, data24, journal26,
   token-history, agenda, lua, special-agenda, dieta, treino, banho, conselho,
   sonho, metas, projetos, norma, estrutura, termos, cost, escrita, roupas,
   state, fixed-state, item-consider) into structured JSON and stores it in
   `journal_docs`, tied to `<username>`.
2. Unless `--no-sync` is passed:
   - Grants missing free (cost=0) log_only actions used by ~/journal/agenda and
     ~/journal/token-history (BANHO, COZINHAR, LIMPEZA, LAVAR ROUPA, VAGAS,
     REFEIÇÃO, TERAPIA, etc.) so the user can log them directly.
   - Imports ~/journal/agenda slots (SEG..SEX, SAB, DOM, FOLGA) into
     `agenda_items` idempotently, without stamping `agenda_updated_at`.
   - Imports ~/journal/lua into `agenda_cycles` idempotently.
   - Imports active PROJETO A / PROJETO B from ~/journal/projetos into
     `projects` idempotently.

Idempotent: safe to re-run whenever ~/journal changes.
"""
from __future__ import annotations

import sys
from datetime import datetime
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from sqlalchemy import select  # noqa: E402

from src.domain.journal_import import parse_journal_repo  # noqa: E402
from src.infrastructure import agenda_repo, journal_repo, orm, repos  # noqa: E402
from src.infrastructure.db import SessionLocal  # noqa: E402


FREE_JOURNAL_ACTIONS = (
    "BANHO",
    "COZINHAR",
    "LIMPEZA",
    "LAVAR ROUPA",
    "VAGAS",
    "REFEIÇÃO",
    "TERAPIA",
    "ÔNIBUS",
    "TRABALHO",
    "SÉRIE",
    "FILME",
    "JOGOS",
    "MÚSICA",
    "LEITURA",
    "VÍDEO",
)

# Map ~/journal/agenda short tokens -> (evove action name or attribute/group label, prefer_action)
AGENDA_LABEL_MAP = {
    "ANOTA": ("DIÁRIO", True),
    "ANITA": ("DIÁRIO", True),
    "BANHO": ("BANHO", True),
    "TREINO": ("TREINO", False),  # attribute root matching all strength/cardio exercises
    "MARMITA": ("COZINHAR", True),
    "ÔNIBUS": ("ÔNIBUS", True),
    "ONIBUS": ("ÔNIBUS", True),
    "LER": ("LEITURA", True),
    "TRABALHO": ("TRABALHO", True),
    "TEMA B": ("ESTUDO", True),
    "ESTUDO": ("ESTUDO", True),
    "MÚSICA": ("MÚSICA", True),
    "MUSICA": ("MÚSICA", True),
    "ENTRETENIMENTO": ("ENTRETENIMENTO", False),  # leisure group label
    "HOUSE ETC": ("LIMPEZA", True),
}

BLOCK_DAYS = {
    "SEG SEX": ("SEG", "TER", "QUA", "QUI", "SEX"),
    "SAB": ("SAB",),
    "DOM": ("DOM",),
    "FOLGA": ("FOLGA",),
}


def _grant_free_actions(username: str) -> list[str]:
    """Ensure the user owns the free log_only actions used in ~/journal."""
    s = SessionLocal()
    added: list[str] = []
    try:
        u = s.execute(select(orm.User).where(orm.User.username == username)).scalar_one_or_none()
        if not u:
            raise SystemExit(f"user '{username}' not found")
        templates = {
            t.action_name: t
            for t in s.execute(
                select(orm.ActionTemplate).where(orm.ActionTemplate.action_name.in_(FREE_JOURNAL_ACTIONS))
            ).scalars().all()
        }
        owned_ids = {
            a.action_id
            for a in s.execute(
                select(orm.Action).where(orm.Action.user_id == u.id, orm.Action.deleted.is_(False))
            ).scalars().all()
        }
        discovered = {
            d.action_name
            for d in s.execute(
                select(orm.UserDiscovery).where(orm.UserDiscovery.user_id == u.id)
            ).scalars().all()
        }
        now = datetime.now().replace(microsecond=0)
        for name in FREE_JOURNAL_ACTIONS:
            tmpl = templates.get(name)
            if not tmpl or tmpl.cost > 0:
                continue
            if tmpl.code not in owned_ids:
                s.add(orm.Action(
                    user_id=u.id,
                    action_id=tmpl.code,
                    name=tmpl.action_name,
                    type=tmpl.type,
                    diff=tmpl.diff,
                    value=0.0,
                    max_value=0.0,
                    score=0.0,
                    deleted=False,
                    token_cost=tmpl.token_cost,
                    token_gain=tmpl.token_gain,
                ))
                added.append(tmpl.action_name)
            if tmpl.action_name not in discovered:
                s.add(orm.UserDiscovery(user_id=u.id, action_name=tmpl.action_name, discovered_at=now))
        s.commit()
        return added
    except Exception:
        s.rollback()
        raise
    finally:
        s.close()


def _sync_agenda_slots(username: str, agenda_doc: dict) -> int:
    """Import slots from parsed ~/journal/agenda idempotently without stamping agenda_updated_at."""
    data = repos.load_user_dict(username) or {}
    actions_by_name = {
        str(a.get("name", "")).upper(): aid
        for aid, a in (data.get("actions") or {}).items()
        if not a.get("deleted") and not a.get("base_action_id")
    }
    existing = repos.load_agenda_items(username)
    seen = {
        (it.get("day"), it.get("start"), it.get("end"), str(it.get("label", "")).upper())
        for it in existing
        if not it.get("date")
    }

    max_n = 0
    for it in existing:
        try:
            max_n = max(max_n, int(str(it.get("id", "")).removeprefix("ag_")))
        except ValueError:
            pass

    blocks = (agenda_doc.get("payload") or {}).get("blocks") or {}
    added = 0
    for blk_name, slots in blocks.items():
        days = BLOCK_DAYS.get(blk_name, ())
        for sl in slots:
            start, end = sl.get("start"), sl.get("end")
            for raw_part in sl.get("items") or []:
                part_up = raw_part.strip().upper()
                mapped_label, prefer_action = AGENDA_LABEL_MAP.get(part_up, (part_up, True))
                action_id = actions_by_name.get(mapped_label) if prefer_action else None
                label_kind = "action" if action_id else "text"
                for d in days:
                    sig = (d, start, end, mapped_label.upper())
                    if sig in seen:
                        continue
                    seen.add(sig)
                    max_n += 1
                    existing.append({
                        "id": f"ag_{max_n:04d}",
                        "day": d,
                        "date": None,
                        "start": start,
                        "end": end,
                        "label": mapped_label,
                        "label_kind": label_kind,
                        "label_id": action_id,
                    })
                    added += 1

    if added:
        repos.save_agenda_items(username, existing, stamp_change=False)
    return added


def _sync_cycles(username: str, lua_doc: dict, agenda_doc: dict | None) -> int:
    have = {c["title"].strip().lower() for c in agenda_repo.list_cycles(username)}
    ent_lines = (agenda_doc.get("payload") or {}).get("entretenimento") if agenda_doc else None
    ent_note = " · ".join(ent_lines) if ent_lines else None
    added = 0
    for item in (lua_doc.get("payload") or {}).get("items") or []:
        title = str(item.get("title") or "").strip()
        if not title or title.lower() in have:
            continue
        kind = item.get("kind") or "custom"
        note = ent_note if kind == "entertainment" else ("atualizar agenda no evove" if kind == "agenda" else None)
        agenda_repo.create_cycle(
            username,
            title=title,
            moons=int(item.get("moons") or 1),
            due_date=item.get("due_date"),
            kind=kind,
            note=note,
        )
        have.add(title.lower())
        added += 1
    return added


def _sync_projects(username: str, proj_doc: dict) -> int:
    have = {p["name"].strip().lower() for p in agenda_repo.list_projects(username)}
    added = 0
    for sec in (proj_doc.get("payload") or {}).get("items") or []:
        title = str(sec.get("title") or "")
        if title.upper().startswith("PROJETO "):
            # Format: "PROJETO A : SANTUARIA STORYLINES" or lines under it
            parts = title.split(":", 1)
            name = parts[1].strip() if len(parts) > 1 and parts[1].strip() else title.strip()
            if name.lower() not in have:
                agenda_repo.create_project(username, name)
                have.add(name.lower())
                added += 1
        for line in sec.get("lines") or []:
            if line.upper().startswith("PROJETO ") and ":" in line:
                name = line.split(":", 1)[1].strip()
                if name and name.lower() not in have:
                    agenda_repo.create_project(username, name)
                    have.add(name.lower())
                    added += 1
    return added


def main(argv: list[str]) -> None:
    dry = "--dry-run" in argv
    no_sync = "--no-sync" in argv
    args = [a for a in argv if not a.startswith("--")]
    if not args:
        sys.exit(__doc__)
    username = args[0]
    journal_dir = Path(args[1]).expanduser() if len(args) > 1 else Path("~/journal").expanduser()
    if not journal_dir.is_dir():
        sys.exit(f"journal dir not found: {journal_dir}")

    docs = parse_journal_repo(journal_dir)
    if dry:
        for d in docs:
            print(f"{d['category']:10s} {d['doc_key']:16s} {d['item_count']:4d} items  ({d['title']})")
        print(f"Total: {len(docs)} documents parsed from {journal_dir}")
        return

    by_key = {}
    for d in docs:
        saved = journal_repo.put_doc(username, d["doc_key"], d["title"], d["category"], d["payload"])
        by_key[d["doc_key"]] = saved
    print(f"Stored {len(docs)} JSON documents in journal_docs for '{username}'")

    if not no_sync:
        granted = _grant_free_actions(username)
        slots_added = _sync_agenda_slots(username, by_key["agenda"]) if "agenda" in by_key else 0
        cycles_added = _sync_cycles(username, by_key["lua"], by_key.get("agenda")) if "lua" in by_key else 0
        projects_added = _sync_projects(username, by_key["projetos"]) if "projetos" in by_key else 0
        print(
            f"Synced for '{username}': +{len(granted)} free actions ({', '.join(granted) or 'none'}), "
            f"+{slots_added} agenda slots, +{cycles_added} lunar cycles, +{projects_added} projects"
        )


if __name__ == "__main__":
    main(sys.argv[1:])
