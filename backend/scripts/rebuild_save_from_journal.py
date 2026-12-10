"""Replace a user's Evove save with one rebuilt directly from ~/journal.

    python scripts/rebuild_save_from_journal.py <username> [<journal_dir>] [--dry-run]

Preserves:
- users row (credentials, email, nickname, passcode)
- sessions (active logins stay signed in)
- user_engine (unlocked modules, story state, entity, passcode)
- allies
- media (titles imported from midea + consumo)

Rebuilds from ~/journal:
- actions & user_discoveries (all routine, leisure, and trained actions used in ~/journal)
- logs & mark_events (replayed chronologically from ~/journal/token-history, 2026-06-15 -> 2026-12-09)
- user_leaf_scores & rank_claims (exact weighted contributions & ranks from trained actions)
- thoughts (dated reflections from ~/journal/journal26 + summaries from ~/journal/activedata26)
- agenda_items (pure ~/journal/agenda slots: SEG..SEX, SAB, DOM, FOLGA; clears old stale items)
- agenda_cycles (~/journal/lua, with agenda_updated_at cleared so NOVA AGENDA waits for an edit)
- projects (~/journal/projetos: SANTUARIA STORYLINES, EVOVE)
- todos (pending items from ~/journal/special-agenda)
- journal_docs (all 24 parsed JSON documents from ~/journal)
- user_state & sequences_state (exact tokens from last token-history balance ÷ 5, marks, points, streak)
"""
from __future__ import annotations

import re
import sys
from datetime import date, datetime, time, timedelta
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from sqlalchemy import select  # noqa: E402

from src.domain.attributes import (  # noqa: E402
    CLAIM_POINTS_PER_RANK,
    CLAIM_SKILL_POINTS_PER_RANK,
    apply_rank_ups,
    claimable_ranks,
    node_total,
    rank_view,
    total_marks,
)
from src.domain.economy import BASE_MAX_TOKENS, INITIAL_POINTS  # noqa: E402
from src.domain.journal_import import parse_journal_repo  # noqa: E402
from src.domain.journey import BASE_MAX_ENERGY  # noqa: E402
from src.domain.marks import DEFAULT_TIERS, options as tier_options, tier_costs, token_cost  # noqa: E402
from src.infrastructure import agenda_repo, journal_repo, orm, repos  # noqa: E402
from src.infrastructure.db import SessionLocal  # noqa: E402

from scripts.import_journal import AGENDA_LABEL_MAP, BLOCK_DAYS  # noqa: E402


# Full set of catalog actions reflecting ~/journal (agenda, token-history, treino, escrita)
JOURNAL_ACTIONS = (
    # log_only routine & leisure
    "TRABALHO", "COZINHAR", "LIMPEZA", "LAVAR ROUPA", "VAGAS",
    "BANHO", "REFEIÇÃO", "ÔNIBUS", "SONO", "TERAPIA", "COMPRAS", "DIRIGIR",
    "MÚSICA", "LEITURA", "SÉRIE", "FILME", "VÍDEO", "JOGOS", "REDES SOCIAIS",
    # trained actions matching token-history, treino, escrita, projetos
    "ESCREVER NARRATIVA", "DIÁRIO", "ESTUDO", "READ",
    "FEATURE (AI)", "FEATURE", "BUG FIX (AI)", "REFACTOR (AI)", "PLANEJAMENTO",
    "DESENHO", "MEDITAÇÃO",
    "AQUECIMENTO", "AGACHAMENTO", "SUPINO", "DESENVOLVIMENTO", "REMADA",
    "ABDOMINAL", "ELEVAÇÃO LATERAL", "ELEVAÇÃO DE PANTURRILHA", "ROSCA",
    "LEVANTAMENTO TERRA", "FLEXÃO", "CORRIDA", "CAMINHADA",
)

# Workout rotation from ~/journal/treino by weekday (0=MON..6=SUN)
TREINO_BY_WEEKDAY = {
    0: "AGACHAMENTO",
    1: "SUPINO",
    2: "ABDOMINAL",
    3: "ELEVAÇÃO DE PANTURRILHA",
    4: "REMADA",
    5: "FLEXÃO",
    6: "FLEXÃO",
}

_PT_MONTHS = {
    "janeiro": 1, "fevereiro": 2, "março": 3, "marco": 3, "abril": 4,
    "maio": 5, "junho": 6, "julho": 7, "agosto": 8, "setembro": 9,
    "outubro": 10, "novembro": 11, "dezembro": 12,
}


def _map_token_entry(action_raw: str, delta_raw: str | None, wd: int) -> tuple[str, int] | None:
    """Map a ~/journal/token-history line to (evove_action_name, tier_option_0_5)."""
    a = " ".join(action_raw.lower().replace("*", "").split())
    if not a or a in ("diário", "overtime"):
        return None
    val = 0
    if delta_raw:
        m = re.search(r"([+-]?\d+)", delta_raw)
        if m:
            val = int(m.group(1))

    if a == "trabalho":
        return ("TRABALHO", 4)
    if a in ("música", "music", "música recurso"):
        return ("MÚSICA", 2)
    if a == "ler":
        return ("LEITURA", 2)
    if a in ("escrita", "escrever"):
        return ("ESCREVER NARRATIVA", 3 if val >= 20 else 2)
    if a in ("projeto", "programar", "programação", "files"):
        return ("FEATURE (AI)", 2)
    if a in ("ads", "estudo", "curso", "legislação", "autoescola", "enem", "reunião ads", "videos estudo"):
        return ("ESTUDO", 2)
    if a == "cozinhar":
        return ("COZINHAR", 3 if val >= 20 else 2)
    if a in ("vagas", "carreira", "negócio"):
        return ("VAGAS", 2)
    if a == "lavar roupa":
        return ("LAVAR ROUPA", 2)
    if a in ("limpar", "limpeza", "casas"):
        return ("LIMPEZA", 2)
    if a in ("série", "serie", "séria"):
        return ("SÉRIE", 2 if val <= -30 else 1)
    if a == "filme":
        if val <= -20:
            return ("FILME", 4)
        if val <= -15:
            return ("FILME", 2)
        return ("FILME", 1)
    if a in ("youtube", "video", "video recurso"):
        if val <= -30:
            return ("VÍDEO", 4)
        if val <= -15:
            return ("VÍDEO", 2)
        return ("VÍDEO", 1)
    if a in ("jogo", "jogos", "grim fandango", "final fantasy"):
        return ("JOGOS", 3 if val <= -25 else 2)
    if a == "instagram":
        return ("REDES SOCIAIS", 1)
    if a == "treino":
        return (TREINO_BY_WEEKDAY.get(wd, "FLEXÃO"), 2)
    if a == "correr":
        return ("CORRIDA", 2)
    if a == "desenho":
        return ("DESENHO", 2)
    if a == "agenda":
        return ("PLANEJAMENTO", 2)
    return None


def _parse_journal26_date(heading: str, year: int = 2026) -> date | None:
    s = heading.lower()
    m = re.search(r"(\d{1,2})\s*/\s*(\d{1,2})", s)
    if m:
        try:
            return date(year, int(m.group(2)), int(m.group(1)))
        except ValueError:
            return None
    m = re.search(r"(\d{1,2})\s+de\s+([a-zç]+)", s)
    if m and m.group(2) in _PT_MONTHS:
        try:
            return date(year, _PT_MONTHS[m.group(2)], int(m.group(1)))
        except ValueError:
            return None
    return None


def _extract_final_tokens(th_days_newest_first: list[dict]) -> int:
    """Read the last recorded token balance from ~/journal/token-history (÷5 scale)."""
    for d in th_days_newest_first:
        for b in reversed(d.get("balances") or []):
            v = int(b.get("value", 0))
            return max(0, min(BASE_MAX_TOKENS, round(v / 5)))
    return 0


def _compute_streak(dates: list[date]) -> int:
    if not dates:
        return 0
    uniq = sorted(set(dates))
    streak = 1
    for i in range(len(uniq) - 1, 0, -1):
        if (uniq[i] - uniq[i - 1]).days == 1:
            streak += 1
        else:
            break
    return streak


def rebuild(username: str, journal_dir: Path, *, dry: bool = False) -> dict:
    docs = parse_journal_repo(journal_dir)
    by_key = {d["doc_key"]: d for d in docs}
    th_days = list(reversed((by_key.get("token_history") or {}).get("payload", {}).get("items", [])))
    ad_days = list(reversed((by_key.get("activedata26") or {}).get("payload", {}).get("items", [])))
    jn_entries = list(reversed((by_key.get("journal26") or {}).get("payload", {}).get("items", [])))

    templates = repos.load_action_templates()
    tree = repos.load_attr_tree()
    contributions = repos.load_all_contributions()

    # Build chronological replay from token-history
    valid_th_days = [d for d in th_days if d.get("date")]
    first_dt = date.fromisoformat(valid_th_days[0]["date"]) if valid_th_days else date.today()
    last_dt = date.fromisoformat(valid_th_days[-1]["date"]) if valid_th_days else date.today()
    streak = _compute_streak([date.fromisoformat(d["date"]) for d in valid_th_days])
    final_tokens = _extract_final_tokens(list(reversed(valid_th_days)))

    action_stats: dict[str, dict] = {
        name: {"value": 0.0, "score": 0.0}
        for name in JOURNAL_ACTIONS
        if name in templates
    }
    leaf_state: dict[str, dict] = {}
    logs_to_insert: list[dict] = []
    mark_events_to_insert: list[dict] = []
    total_user_marks = 0
    next_log_id = 730001

    for d in valid_th_days:
        dt = date.fromisoformat(d["date"])
        day_num = (dt - first_dt).days + 1
        wd = dt.weekday()
        order = 0
        for ent in d.get("entries") or []:
            mapped = _map_token_entry(ent.get("action") or "", ent.get("delta"), wd)
            if not mapped:
                continue
            act_name, opt = mapped
            meta = templates.get(act_name)
            if not meta:
                continue
            code = meta["code"]
            tiers = meta.get("tiers") or DEFAULT_TIERS
            opts = tier_options(tiers)
            opt_idx = min(max(0, opt), len(opts) - 1)
            opt_label = opts[opt_idx]["label"]
            marks = opt_idx
            log_only = bool(meta.get("log_only"))
            tc = token_cost(tiers, opt_idx, 0) if tier_costs(tiers) else int(meta.get("token_cost") or 0)
            tg = int(meta.get("token_gain") or 0)
            tok_delta = tg - tc

            order += 1
            ts = datetime.combine(dt, time(9 + min(13, order), (order * 7) % 60, 0))
            action_stats.setdefault(act_name, {"value": 0.0, "score": 0.0})
            action_stats[act_name]["value"] += 1.0
            action_stats[act_name]["score"] += float(marks)

            if not log_only:
                total_user_marks += marks
                for leaf_key, weight in contributions.get(act_name, []):
                    if leaf_key not in tree.leaves_by_key:
                        continue
                    cur = leaf_state.get(leaf_key) or {"marks": 0.0, "rank_index": 0, "at": ts}
                    nm, ri = apply_rank_ups(cur["marks"] + marks * float(weight), cur["rank_index"])
                    leaf_state[leaf_key] = {"marks": nm, "rank_index": ri, "at": ts}

            mark_events_to_insert.append({
                "engine_action_id": code,
                "action_id": code,
                "acted_at": ts,
                "option_index": opt_idx,
                "amount": float(marks),
                "marks": marks,
            })
            logs_to_insert.append({
                "log_id": next_log_id,
                "timestamp": ts,
                "content": f"{act_name} [{opt_label}]",
                "marks": marks,
                "tokens": tok_delta,
                "day_num": day_num,
                "order_in_day": order,
            })
            next_log_id += 1

    # Compute claimed ranks & points from earned leaf scores
    leaf_totals = {k: total_marks(v["marks"], v["rank_index"]) for k, v in leaf_state.items()}
    memo: dict[str, float] = {}
    rank_claims: dict[str, int] = {}
    earned_points = 0
    earned_sp = 0
    for key in tree.nodes_by_key:
        rv = rank_view(node_total(key, leaf_totals, tree, memo))
        n = claimable_ranks(rv["rank_index"], 0, tree.degree(key))
        if n > 0:
            rank_claims[key] = rv["rank_index"]
            earned_points += n * CLAIM_POINTS_PER_RANK
            earned_sp += n * CLAIM_SKILL_POINTS_PER_RANK

    # Collect day thoughts from journal26 + activedata26 summaries
    day_thoughts: dict[date, str] = {}
    for d in ad_days:
        if d.get("date") and d.get("summary"):
            day_thoughts[date.fromisoformat(d["date"])] = f"em resumo, {d['summary']}"
    for e in jn_entries:
        dt = _parse_journal26_date(e.get("heading") or "", 2026)
        body = (e.get("body") or "").strip()
        if dt and body:
            day_thoughts[dt] = body

    # Pending todos from special-agenda (open VAGAS + future COMPROMISSOS)
    sa_payload = (by_key.get("special_agenda") or {}).get("payload") or {}
    todos_to_create: list[tuple[str, date | None]] = []
    for v in sa_payload.get("vagas") or []:
        st = str(v.get("status") or "").upper()
        if st not in ("FEITO", "RECUSADO"):
            todos_to_create.append((f"Vaga: {v.get('company')} ({st.lower()})", None))
    for c in sa_payload.get("compromissos") or []:
        d_str = c.get("date")
        dt = date.fromisoformat(d_str) if d_str and len(d_str) == 10 else None
        if dt and dt >= date.today():
            todos_to_create.append((c.get("title") or "compromisso", dt))

    summary = {
        "username": username,
        "actions": len(action_stats),
        "logs": len(logs_to_insert),
        "marks": total_user_marks,
        "leaves_trained": len(leaf_state),
        "ranks_claimed_nodes": len(rank_claims),
        "points": INITIAL_POINTS + earned_points,
        "skill_points": earned_sp,
        "tokens": final_tokens,
        "day_thoughts": len(day_thoughts),
        "todos": len(todos_to_create),
        "first_date": first_dt.isoformat(),
        "last_date": last_dt.isoformat(),
        "streak": streak,
        "docs": len(docs),
    }
    if dry:
        return summary

    # Persist everything cleanly in DB for `username`
    s = SessionLocal()
    try:
        u = s.execute(select(orm.User).where(orm.User.username == username)).scalar_one_or_none()
        if not u:
            raise SystemExit(f"user '{username}' not found")
        uid = u.id
        now = datetime.now().replace(microsecond=0)

        # Clear old save tables (keeping users, sessions, user_engine, allies, media!)
        for model in (
            orm.MarkEvent, orm.Log, orm.Thought, orm.AgendaItem, orm.AgendaCycle,
            orm.Todo, orm.Project, orm.Action, orm.Attribute, orm.UserLeafScore,
            orm.RankClaim, orm.UserAttribute, orm.PatchAttribute, orm.UserDiscovery,
            orm.Battle, orm.UserEquipment, orm.AcquiredSkill,
        ):
            s.query(model).filter_by(user_id=uid).delete()
        s.flush()

        # 1. UserState
        st = s.execute(select(orm.UserState).where(orm.UserState.user_id == uid)).scalar_one_or_none()
        if st is None:
            st = orm.UserState(user_id=uid)
            s.add(st)
        st.score = 0.0
        st.marks = total_user_marks
        st.energy = BASE_MAX_ENERGY
        st.tokens = final_tokens
        st.max_tokens = BASE_MAX_TOKENS
        st.build_points = INITIAL_POINTS + earned_points
        st.skill_points = earned_sp
        st.stage = 1
        st.journey_started_at = now
        st.journey_points = 0
        st.journey_resets = 0
        st.recover_small_at = None
        st.recover_large_at = None
        st.recover_uses = 0
        st.discover_date = None
        st.discover_used = 0
        st.agenda_updated_at = None
        st.day_off_date = None
        st.date = date.today()

        # 2. SequencesState
        seq = s.execute(select(orm.SequencesState).where(orm.SequencesState.user_id == uid)).scalar_one_or_none()
        if seq is None:
            seq = orm.SequencesState(user_id=uid)
            s.add(seq)
        seq.first_activity_date = first_dt
        seq.last_active_date = last_dt
        seq.consecutive_days = streak

        # 3. Actions & Discoveries
        actions_by_name: dict[str, str] = {}
        for act_name, stats in action_stats.items():
            meta = templates[act_name]
            code = meta["code"]
            actions_by_name[act_name] = code
            s.add(orm.Action(
                user_id=uid,
                action_id=code,
                name=act_name,
                type=int(meta.get("type") or 0),
                diff=int(meta.get("diff") or 0),
                value=float(stats["value"]),
                max_value=0.0,
                score=float(stats["score"]),
                deleted=False,
                token_cost=int(meta.get("token_cost") or 0),
                token_gain=int(meta.get("token_gain") or 0),
            ))
            s.add(orm.UserDiscovery(user_id=uid, action_name=act_name, discovered_at=now))

        # 4. Leaf scores & Rank claims
        node_ids = {k: i for i, k in s.execute(select(orm.AttrNode.id, orm.AttrNode.key)).all()}
        for leaf_key, st_leaf in leaf_state.items():
            nid = node_ids.get(leaf_key)
            if nid is not None:
                s.add(orm.UserLeafScore(
                    user_id=uid,
                    leaf_id=nid,
                    marks=float(st_leaf["marks"]),
                    rank_index=int(st_leaf["rank_index"]),
                    last_updated_at=st_leaf["at"],
                ))
        for key, ri in rank_claims.items():
            s.add(orm.RankClaim(user_id=uid, node_key=key, claimed_rank=int(ri)))

        # 5. Logs & MarkEvents
        for lg in logs_to_insert:
            s.add(orm.Log(
                user_id=uid,
                log_id=lg["log_id"],
                timestamp=lg["timestamp"],
                content=lg["content"],
                status="[CLOUD]",
                xp=0,
                marks=lg["marks"],
                tokens=lg["tokens"],
                day_num=lg["day_num"],
                order_in_day=lg["order_in_day"],
                period=None,
                agenda_item=None,
                on_time=False,
                undo=None,
            ))
        for me in mark_events_to_insert:
            s.add(orm.MarkEvent(
                user_id=uid,
                engine_action_id=me["engine_action_id"],
                action_id=me["action_id"],
                acted_at=me["acted_at"],
                option_index=me["option_index"],
                amount=me["amount"],
                marks=me["marks"],
            ))

        # 6. Day thoughts
        for dt, text in sorted(day_thoughts.items()):
            ts = datetime.combine(dt, time(23, 0, 0))
            s.add(orm.Thought(
                user_id=uid,
                day=dt,
                log_id=None,
                content=text,
                media_id=None,
                created_at=ts,
                updated_at=ts,
            ))

        # 7. Pure ~/journal/agenda slots (no stale old slots!)
        blocks = (by_key.get("agenda") or {}).get("payload", {}).get("blocks") or {}
        ag_n = 0
        for blk_name, slots in blocks.items():
            days = BLOCK_DAYS.get(blk_name, ())
            for sl in slots:
                start, end = sl.get("start"), sl.get("end")
                for raw_part in sl.get("items") or []:
                    part_up = raw_part.strip().upper()
                    mapped_label, prefer_action = AGENDA_LABEL_MAP.get(part_up, (part_up, True))
                    action_id = actions_by_name.get(mapped_label) if prefer_action else None
                    label_kind = "action" if action_id else "text"
                    for d_code in days:
                        ag_n += 1
                        s.add(orm.AgendaItem(
                            user_id=uid,
                            item_id=f"ag_{ag_n:04d}",
                            day=d_code,
                            date=None,
                            start_time=start,
                            end_time=end,
                            label=mapped_label,
                            label_kind=label_kind,
                            label_id=action_id,
                        ))
        summary["agenda_slots"] = ag_n

        s.commit()
    except Exception:
        s.rollback()
        raise
    finally:
        s.close()

    # 8. Refresh all 24 JSON journal_docs (with the fixed dates!)
    for d in docs:
        journal_repo.put_doc(username, d["doc_key"], d["title"], d["category"], d["payload"])

    # 9. Sync lunar cycles (lua), projects (projetos), and pending todos (special-agenda)
    ent_lines = (by_key.get("agenda") or {}).get("payload", {}).get("entretenimento")
    ent_note = " · ".join(ent_lines) if ent_lines else None
    for item in (by_key.get("lua") or {}).get("payload", {}).get("items") or []:
        kind = item.get("kind") or "custom"
        note = ent_note if kind == "entertainment" else ("atualizar agenda no evove" if kind == "agenda" else None)
        agenda_repo.create_cycle(
            username,
            title=item.get("title"),
            moons=int(item.get("moons") or 1),
            due_date=item.get("due_date"),
            kind=kind,
            note=note,
        )

    for sec in (by_key.get("projetos") or {}).get("payload", {}).get("items") or []:
        title = str(sec.get("title") or "")
        if title.upper().startswith("PROJETO "):
            parts = title.split(":", 1)
            name = parts[1].strip() if len(parts) > 1 and parts[1].strip() else title.strip()
            agenda_repo.create_project(username, name)
        for line in sec.get("lines") or []:
            if line.upper().startswith("PROJETO ") and ":" in line:
                name = line.split(":", 1)[1].strip()
                if name:
                    agenda_repo.create_project(username, name)

    vagas_code = actions_by_name.get("VAGAS")
    for todo_title, deadline in todos_to_create:
        a_ids = [vagas_code] if vagas_code and todo_title.startswith("Vaga:") else []
        agenda_repo.create_todo(username, todo_title, a_ids, deadline=deadline.isoformat() if deadline else None)

    return summary


def main(argv: list[str]) -> None:
    dry = "--dry-run" in argv
    args = [a for a in argv if not a.startswith("--")]
    if not args:
        sys.exit(__doc__)
    username = args[0]
    journal_dir = Path(args[1]).expanduser() if len(args) > 1 else Path("~/journal").expanduser()
    res = rebuild(username, journal_dir, dry=dry)
    for k, v in res.items():
        print(f"  {k}: {v}")


if __name__ == "__main__":
    main(sys.argv[1:])
