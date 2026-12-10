"""DB repositories. Public functions accept/return dicts/lists in the same
shape the JSON files used so handlers don't need to change their internals.

Each public function manages its own session and commits/closes. For now
that is fine — endpoints touch one user-aggregate at a time.
"""
from __future__ import annotations

import json
from datetime import datetime, date

from sqlalchemy import select, update, func
from sqlalchemy.orm import Session

from src.domain.economy import BASE_MAX_TOKENS
from src.domain.journey import BASE_MAX_ENERGY
from src.infrastructure.db import SessionLocal
from src.infrastructure import auth, orm

_LOG_TS_FMT = "%d %m %Y : %H:%M:%S"


# ---------- helpers ----------

def _get_user(session: Session, username: str) -> orm.User | None:
    return session.execute(select(orm.User).where(orm.User.username == username)).scalar_one_or_none()


def _ensure_user(session: Session, username: str) -> orm.User:
    user = _get_user(session, username)
    if user is None:
        user = orm.User(username=username, created_at=datetime.now())
        session.add(user)
        session.flush()
    return user


def _parse_date(s):
    if not s:
        return None
    if isinstance(s, date) and not isinstance(s, datetime):
        return s
    for fmt in ("%Y-%m-%d", "%d %m %Y"):
        try:
            return datetime.strptime(str(s).strip(), fmt).date()
        except ValueError:
            continue
    return None


def _parse_log_dt(s):
    if not s:
        return None
    if isinstance(s, datetime):
        return s
    try:
        return datetime.strptime(str(s).strip(), _LOG_TS_FMT)
    except ValueError:
        return None


def _fmt_log_dt(dt: datetime | None) -> str:
    if not dt:
        return ""
    return dt.strftime(_LOG_TS_FMT)


def _iso_dt(dt: datetime | None) -> str | None:
    return dt.isoformat(timespec="seconds") if dt else None


def _date_iso(d: date | None) -> str | None:
    return d.isoformat() if d else None


# ---------- helpers (shared with CLI) ----------

def day_for_user(username: str, date_obj) -> int:
    """Return the day number for this user given a date (1-indexed from first_activity_date)."""
    data = load_sequences(username)
    first = data.get("first_activity_date")
    if not first:
        return 0
    try:
        if hasattr(date_obj, "date"):
            date_obj = date_obj.date()
        first_dt = datetime.strptime(str(first), "%d %m %Y").date()
        return (date_obj - first_dt).days + 1
    except Exception:
        return 0


# ---------- users ----------

def list_usernames() -> list[str]:
    s = SessionLocal()
    try:
        return [u for (u,) in s.execute(select(orm.User.username).order_by(orm.User.username)).all()]
    finally:
        s.close()


def user_exists(username: str) -> bool:
    s = SessionLocal()
    try:
        return _get_user(s, username) is not None
    finally:
        s.close()


def delete_user(username: str) -> bool:
    s = SessionLocal()
    try:
        u = _get_user(s, username)
        if not u:
            return False
        s.delete(u)
        s.commit()
        return True
    except Exception:
        s.rollback()
        raise
    finally:
        s.close()


# ---------- user.json shape ----------

def load_user_dict(username: str) -> dict | None:
    """Return user.json-shaped dict, or None if user not in DB."""
    s = SessionLocal()
    try:
        u = _get_user(s, username)
        if not u:
            return None
        return _user_to_dict(s, u)
    finally:
        s.close()


def _user_to_dict(s: Session, u: orm.User) -> dict:
    state = s.execute(select(orm.UserState).where(orm.UserState.user_id == u.id)).scalar_one_or_none()
    tutorial_rows = s.execute(select(orm.UserTutorial).where(orm.UserTutorial.user_id == u.id)).scalars().all()
    actions_rows = s.execute(select(orm.Action).where(orm.Action.user_id == u.id)).scalars().all()
    attrs_rows = s.execute(select(orm.Attribute).where(orm.Attribute.user_id == u.id)).scalars().all()
    skills_rows = s.execute(select(orm.AcquiredSkill).where(orm.AcquiredSkill.user_id == u.id)).scalars().all()

    actions: dict = {}
    for a in actions_rows:
        actions[a.action_id] = {
            "id": a.action_id,
            "name": a.name,
            "type": a.type,
            "diff": a.diff,
            "value": a.value,
            "max_value": a.max_value,
            "score": a.score,
            "deleted": a.deleted,
            "logic_type": a.logic_type,
            "sub_logic_type": a.sub_logic_type,
            "token_cost": a.token_cost,
            "token_gain": a.token_gain,
            "base_action_id": a.base_action_id,
        }

    attributes: dict = {}
    for at in attrs_rows:
        related = [r.action_id for r in s.execute(
            select(orm.AttributeAction).where(orm.AttributeAction.attribute_pk == at.id)
        ).scalars().all()]
        attributes[at.attr_id] = {
            "id": at.attr_id,
            "name": at.name,
            "related_actions": related,
            "children": [],
            "parent": [],
            "total_score": at.total_score,
        }

    metadata: dict = {
        "username": u.username,
        "mode": state.mode if state else "progressive",
        "energy": state.energy if state else BASE_MAX_ENERGY,
        "marks": int(state.marks) if state else 0,
        "stage": state.stage if state else 1,
        "skill_points": state.skill_points if state else 0,
        "build_points": state.build_points if state else 0,
        "tokens": state.tokens if state else 0,
        "max_tokens": state.max_tokens if state else BASE_MAX_TOKENS,
        "journey_started_at": (
            state.journey_started_at.isoformat(timespec="seconds")
            if state and state.journey_started_at else None
        ),
        "journey_points": state.journey_points if state else 0,
        "journey_resets": state.journey_resets if state else 0,
        "recover_small_at": _iso_dt(state.recover_small_at) if state else None,
        "recover_large_at": _iso_dt(state.recover_large_at) if state else None,
        "recover_uses": state.recover_uses if state else 0,
        "discover_date": _date_iso(state.discover_date) if state else None,
        "discover_used": state.discover_used if state else 0,
        "agenda_updated_at": _iso_dt(state.agenda_updated_at) if state else None,
        "day_off_date": _date_iso(state.day_off_date) if state else None,
        "nickname": u.nickname,
        "date": _date_iso(state.date) if state else None,
        "tutorial": {
            t.key: {"status": t.status, "priority": t.priority} for t in tutorial_rows
        },
    }

    return {
        "username": u.username,
        "marks": int(state.marks) if state else 0,
        "value": 0,
        "attributes": attributes,
        "actions": actions,
        "parameters": {},
        "statuses": {},
        "shop_items": {},
        "shop_action_links": {},
        "tags": {},
        "action_tags": {},
        "param_tags": {},
        "logic_types": {},
        "sublogic_types": {},
        "skills": [s_.skill_id for s_ in skills_rows],
        "metadata": metadata,
    }


def save_user_dict(username: str, data: dict) -> None:
    """Replace all user-aggregate state with `data` (user.json-shaped)."""
    s = SessionLocal()
    try:
        u = _ensure_user(s, username)
        _write_state(s, u, data)
        _write_tutorial(s, u, data)
        _write_actions(s, u, data)
        _write_attributes(s, u, data)
        _write_skills(s, u, data)
        s.commit()
    except Exception:
        s.rollback()
        raise
    finally:
        s.close()


def _write_state(s: Session, u: orm.User, data: dict):
    md = data.get("metadata") or {}
    state = s.execute(select(orm.UserState).where(orm.UserState.user_id == u.id)).scalar_one_or_none()
    if state is None:
        state = orm.UserState(user_id=u.id)
        s.add(state)
    state.marks = int(data.get("marks", 0) or 0)
    state.energy = int(md.get("energy", BASE_MAX_ENERGY) or 0)
    state.tokens = int(md.get("tokens", 50) or 0)
    state.max_tokens = int(md.get("max_tokens", BASE_MAX_TOKENS) or BASE_MAX_TOKENS)
    state.build_points = int(md.get("build_points", 0) or 0)
    state.skill_points = int(md.get("skill_points", 0) or 0)
    state.stage = int(md.get("stage", 1) or 1)
    state.mode = str(md.get("mode", "progressive") or "progressive")
    state.date = _parse_date(md.get("date")) or state.date
    started = md.get("journey_started_at")
    state.journey_started_at = datetime.fromisoformat(started) if started else None
    state.journey_points = int(md.get("journey_points", 0) or 0)
    state.journey_resets = int(md.get("journey_resets", 0) or 0)
    for kind in ("small", "large"):
        raw = md.get(f"recover_{kind}_at")
        setattr(state, f"recover_{kind}_at", datetime.fromisoformat(raw) if raw else None)
    state.recover_uses = int(md.get("recover_uses", 0) or 0)
    state.discover_date = _parse_date(md.get("discover_date"))
    state.discover_used = int(md.get("discover_used", 0) or 0)
    if "day_off_date" in md:
        state.day_off_date = _parse_date(md.get("day_off_date"))


def _write_tutorial(s: Session, u: orm.User, data: dict):
    md = data.get("metadata") or {}
    tutorial = md.get("tutorial") or {}
    s.query(orm.UserTutorial).filter_by(user_id=u.id).delete()
    s.flush()
    for key, val in tutorial.items():
        if not isinstance(val, dict):
            continue
        s.add(orm.UserTutorial(
            user_id=u.id,
            key=str(key)[:64],
            status=bool(val.get("status")),
            priority=int(val.get("priority", 0) or 0),
        ))


def _write_actions(s: Session, u: orm.User, data: dict):
    actions = (data.get("actions") or {}) or {}
    s.query(orm.Action).filter_by(user_id=u.id).delete()
    s.flush()
    for aid, a in actions.items():
        s.add(orm.Action(
            user_id=u.id,
            action_id=str(aid),
            name=str(a.get("name", "") or ""),
            type=int(a.get("type", 0) or 0),
            diff=int(a.get("diff", 0) or 0),
            value=float(a.get("value", 0) or 0),
            max_value=float(a.get("max_value", 0) or 0),
            score=float(a.get("score", 0) or 0),
            deleted=bool(a.get("deleted", False)),
            logic_type=a.get("logic_type") or None,
            sub_logic_type=a.get("sub_logic_type") or None,
            token_cost=int(a.get("token_cost", 0) or 0),
            token_gain=int(a.get("token_gain", 0) or 0),
            base_action_id=a.get("base_action_id") or None,
        ))


def _write_attributes(s: Session, u: orm.User, data: dict):
    attrs = (data.get("attributes") or {}) or {}
    s.query(orm.Attribute).filter_by(user_id=u.id).delete()
    s.flush()
    for aid, a in attrs.items():
        attr = orm.Attribute(
            user_id=u.id,
            attr_id=str(aid),
            name=str(a.get("name", "") or ""),
            total_score=float(a.get("total_score", 0) or 0),
        )
        s.add(attr)
        s.flush()
        seen = set()
        for action_id in (a.get("related_actions") or []):
            sid = str(action_id)
            if sid in seen:
                continue
            seen.add(sid)
            s.add(orm.AttributeAction(attribute_pk=attr.id, action_id=sid))


def _write_skills(s: Session, u: orm.User, data: dict):
    skills = data.get("skills") or []
    s.query(orm.AcquiredSkill).filter_by(user_id=u.id).delete()
    s.flush()
    for sid in skills:
        s.add(orm.AcquiredSkill(user_id=u.id, skill_id=str(sid)))


# ---------- logs ----------

def load_logs(username: str) -> list[dict]:
    s = SessionLocal()
    try:
        u = _get_user(s, username)
        if not u:
            return []
        rows = s.execute(
            select(orm.Log).where(orm.Log.user_id == u.id).order_by(orm.Log.timestamp.asc(), orm.Log.id.asc())
        ).scalars().all()
        return [_log_to_dict(r) for r in rows]
    finally:
        s.close()


def _log_to_dict(r: orm.Log) -> dict:
    return {
        "id": r.log_id,
        "timestamp": _fmt_log_dt(r.timestamp),
        "content": r.content,
        "status": r.status,
        "xp": r.xp,
        "marks": int(r.marks or 0),
        "tokens": r.tokens,
        "coord": [r.day_num, r.order_in_day],
        "period": r.period,
        "agenda_item": r.agenda_item,
        "on_time": bool(r.on_time),
        "undo": json.loads(r.undo) if r.undo else None,
    }


def save_logs(username: str, logs: list[dict]) -> None:
    """Replace all logs for the user."""
    s = SessionLocal()
    try:
        u = _ensure_user(s, username)
        s.query(orm.Log).filter_by(user_id=u.id).delete()
        s.flush()
        for log in logs:
            ts = _parse_log_dt(log.get("timestamp")) or datetime.now()
            coord = log.get("coord") or [0, 0]
            try:
                day = int(coord[0]) if len(coord) > 0 else 0
                order = int(coord[1]) if len(coord) > 1 else 0
            except (TypeError, ValueError):
                day, order = 0, 0
            try:
                lid = int(log.get("id", 0) or 0)
            except (TypeError, ValueError):
                lid = 0
            s.add(orm.Log(
                user_id=u.id,
                log_id=lid,
                timestamp=ts,
                content=str(log.get("content", "") or ""),
                status=str(log.get("status", "[CLOUD]") or "[CLOUD]")[:32],
                xp=int(log.get("xp", 0) or 0),
            marks=int(log.get("marks", 0) or 0),
                tokens=int(log.get("tokens", 0) or 0),
                day_num=day,
                order_in_day=order,
                period=log.get("period"),
                agenda_item=log.get("agenda_item") or None,
                on_time=bool(log.get("on_time")),
                undo=json.dumps(log["undo"]) if log.get("undo") else None,
            ))
        s.commit()
    except Exception:
        s.rollback()
        raise
    finally:
        s.close()


def append_log(username: str, log: dict) -> None:
    """Insert a single log row. Caller already populated id/coord."""
    s = SessionLocal()
    try:
        u = _ensure_user(s, username)
        ts = _parse_log_dt(log.get("timestamp")) or datetime.now()
        coord = log.get("coord") or [0, 0]
        try:
            day = int(coord[0]) if len(coord) > 0 else 0
            order = int(coord[1]) if len(coord) > 1 else 0
        except (TypeError, ValueError):
            day, order = 0, 0
        try:
            lid = int(log.get("id", 0) or 0)
        except (TypeError, ValueError):
            lid = 0
        s.add(orm.Log(
            user_id=u.id,
            log_id=lid,
            timestamp=ts,
            content=str(log.get("content", "") or ""),
            status=str(log.get("status", "[CLOUD]") or "[CLOUD]")[:32],
            xp=int(log.get("xp", 0) or 0),
            marks=int(log.get("marks", 0) or 0),
            tokens=int(log.get("tokens", 0) or 0),
            day_num=day,
            order_in_day=order,
            period=log.get("period"),
            agenda_item=log.get("agenda_item") or None,
            on_time=bool(log.get("on_time")),
            undo=json.dumps(log["undo"]) if log.get("undo") else None,
        ))
        s.commit()
    except Exception:
        s.rollback()
        raise
    finally:
        s.close()


def delete_log(username: str, log_id: int) -> dict | None:
    s = SessionLocal()
    try:
        u = _get_user(s, username)
        if not u:
            return None
        row = s.execute(
            select(orm.Log).where(orm.Log.user_id == u.id, orm.Log.log_id == int(log_id))
        ).scalar_one_or_none()
        if not row:
            return None
        snap = _log_to_dict(row)
        s.delete(row)
        s.commit()
        return snap
    except Exception:
        s.rollback()
        raise
    finally:
        s.close()


def update_log_content(username: str, log_id: int, content: str) -> dict | None:
    s = SessionLocal()
    try:
        u = _get_user(s, username)
        if not u:
            return None
        row = s.execute(
            select(orm.Log).where(orm.Log.user_id == u.id, orm.Log.log_id == int(log_id))
        ).scalar_one_or_none()
        if not row:
            return None
        row.content = str(content)
        s.commit()
        return _log_to_dict(row)
    except Exception:
        s.rollback()
        raise
    finally:
        s.close()


def shift_log_day(username: str, log_id: int, delta: int) -> dict | None:
    """Move a log's day_num by `delta` days and append it to the target day's order."""
    s = SessionLocal()
    try:
        u = _get_user(s, username)
        if not u:
            return None
        row = s.execute(
            select(orm.Log).where(orm.Log.user_id == u.id, orm.Log.log_id == int(log_id))
        ).scalar_one_or_none()
        if not row:
            return None
        new_day = row.day_num + int(delta)
        if new_day < 0:
            return None
        max_order = s.execute(
            select(func.max(orm.Log.order_in_day))
            .where(orm.Log.user_id == u.id, orm.Log.day_num == new_day)
        ).scalar() or 0
        new_order = max_order + 1
        # Use a direct UPDATE to avoid identity-map stale-read with expire_on_commit=False.
        s.execute(
            update(orm.Log)
            .where(orm.Log.user_id == u.id, orm.Log.log_id == int(log_id))
            .values(day_num=new_day, order_in_day=new_order)
            .execution_options(synchronize_session=False)
        )
        s.commit()
        # Build the result from already-known values; no re-read needed.
        return {
            "id": row.log_id,
            "timestamp": _fmt_log_dt(row.timestamp),
            "content": row.content,
            "status": row.status,
            "xp": row.xp,
            "marks": int(row.marks or 0),
            "coord": [new_day, new_order],
        }
    except Exception:
        s.rollback()
        raise
    finally:
        s.close()


# ---------- agenda ----------

def load_agenda_items(username: str) -> list[dict]:
    s = SessionLocal()
    try:
        u = _get_user(s, username)
        if not u:
            return []
        rows = s.execute(
            select(orm.AgendaItem).where(orm.AgendaItem.user_id == u.id).order_by(orm.AgendaItem.id.asc())
        ).scalars().all()
        return [_agenda_to_dict(r) for r in rows]
    finally:
        s.close()


def _agenda_to_dict(r: orm.AgendaItem) -> dict:
    return {
        "id": r.item_id,
        "day": r.day,
        "date": _date_iso(r.date),
        "start": r.start_time,
        "end": r.end_time,
        "label": r.label,
        "label_kind": r.label_kind,
        "label_id": r.label_id,
    }


def save_agenda_items(username: str, items: list[dict], *, stamp_change: bool = True) -> None:
    s = SessionLocal()
    try:
        u = _ensure_user(s, username)
        s.query(orm.AgendaItem).filter_by(user_id=u.id).delete()
        s.flush()
        for it in items:
            s.add(orm.AgendaItem(
                user_id=u.id,
                item_id=str(it.get("id", "") or ""),
                day=it.get("day"),
                date=_parse_date(it.get("date")),
                start_time=it.get("start"),
                end_time=it.get("end"),
                label=str(it.get("label", "") or ""),
                label_kind=str(it.get("label_kind", "text") or "text")[:16],
                label_id=it.get("label_id") or None,
            ))
        if stamp_change:
            state = s.execute(select(orm.UserState).where(orm.UserState.user_id == u.id)).scalar_one_or_none()
            if state is not None:
                state.agenda_updated_at = datetime.now().replace(microsecond=0)
        s.commit()
    except Exception:
        s.rollback()
        raise
    finally:
        s.close()


def is_day_off(username: str, day: date) -> bool:
    s = SessionLocal()
    try:
        u = _get_user(s, username)
        if not u:
            return False
        state = s.execute(select(orm.UserState).where(orm.UserState.user_id == u.id)).scalar_one_or_none()
        return bool(state and state.day_off_date == day)
    finally:
        s.close()


def set_day_off(username: str, day: date, on: bool | None = None) -> bool:
    """Toggle or set whether `day` uses the FOLGA schedule. Returns the new state."""
    s = SessionLocal()
    try:
        u = _ensure_user(s, username)
        state = s.execute(select(orm.UserState).where(orm.UserState.user_id == u.id)).scalar_one_or_none()
        if state is None:
            state = orm.UserState(user_id=u.id)
            s.add(state)
        cur = state.day_off_date == day
        target = (not cur) if on is None else bool(on)
        state.day_off_date = day if target else None
        s.commit()
        return target
    except Exception:
        s.rollback()
        raise
    finally:
        s.close()


# ---------- projects ----------

def load_projects(username: str) -> list[dict]:
    s = SessionLocal()
    try:
        u = _get_user(s, username)
        if not u:
            return []
        rows = s.execute(
            select(orm.Project).where(orm.Project.user_id == u.id).order_by(orm.Project.id.asc())
        ).scalars().all()
        out = []
        for p in rows:
            actions = [r.action_id for r in s.execute(
                select(orm.ProjectAction).where(orm.ProjectAction.project_pk == p.id)
            ).scalars().all()]
            attrs = [r.attr_id for r in s.execute(
                select(orm.ProjectAttribute).where(orm.ProjectAttribute.project_pk == p.id)
            ).scalars().all()]
            out.append({
                "id": p.project_id,
                "name": p.name,
                "deadline": _date_iso(p.deadline),
                "active": p.active,
                "related_actions": actions,
                "related_attributes": attrs,
                "created_at": _fmt_log_dt(p.created_at),
            })
        return out
    finally:
        s.close()


def save_projects(username: str, items: list[dict]) -> None:
    s = SessionLocal()
    try:
        u = _ensure_user(s, username)
        s.query(orm.Project).filter_by(user_id=u.id).delete()
        s.flush()
        for p in items:
            proj = orm.Project(
                user_id=u.id,
                project_id=str(p.get("id", "") or ""),
                name=str(p.get("name", "") or ""),
                deadline=_parse_date(p.get("deadline")),
                active=bool(p.get("active", True)),
                created_at=_parse_log_dt(p.get("created_at")) or datetime.now(),
            )
            s.add(proj)
            s.flush()
            seen_a = set()
            for aid in (p.get("related_actions") or []):
                sid = str(aid)
                if sid in seen_a:
                    continue
                seen_a.add(sid)
                s.add(orm.ProjectAction(project_pk=proj.id, action_id=sid))
            seen_at = set()
            for attr_id in (p.get("related_attributes") or []):
                sid = str(attr_id)
                if sid in seen_at:
                    continue
                seen_at.add(sid)
                s.add(orm.ProjectAttribute(project_pk=proj.id, attr_id=sid))
        s.commit()
    except Exception:
        s.rollback()
        raise
    finally:
        s.close()


# ---------- sequences state ----------

def load_sequences(username: str) -> dict:
    s = SessionLocal()
    try:
        u = _get_user(s, username)
        if not u:
            return {}
        st = s.execute(
            select(orm.SequencesState).where(orm.SequencesState.user_id == u.id)
        ).scalar_one_or_none()
        if not st:
            return {}
        return {
            "first_activity_date": st.first_activity_date.strftime("%d %m %Y") if st.first_activity_date else None,
            "last_active_date": st.last_active_date.strftime("%d %m %Y") if st.last_active_date else None,
            "consecutive_days": st.consecutive_days,
            "sequences": [],
        }
    finally:
        s.close()


def save_sequences(username: str, data: dict) -> None:
    s = SessionLocal()
    try:
        u = _ensure_user(s, username)
        st = s.execute(
            select(orm.SequencesState).where(orm.SequencesState.user_id == u.id)
        ).scalar_one_or_none()
        if st is None:
            st = orm.SequencesState(user_id=u.id)
            s.add(st)
        st.first_activity_date = _parse_date(data.get("first_activity_date"))
        st.last_active_date = _parse_date(data.get("last_active_date"))
        st.consecutive_days = int(data.get("consecutive_days", 0) or 0)
        s.commit()
    except Exception:
        s.rollback()
        raise
    finally:
        s.close()


# ---------- create user ----------

def create_user(username: str, initial_user: dict, initial_sequences: dict | None = None,
                password_hash: str = "") -> None:
    s = SessionLocal()
    try:
        if _get_user(s, username):
            from fastapi import HTTPException
            raise HTTPException(status_code=409, detail="user already exists")
        u = orm.User(username=username, password_hash=password_hash, created_at=datetime.now())
        u.nickname, u.passcode = new_nickname(s), new_passcode(s)
        s.add(u)
        s.flush()
        _write_state(s, u, initial_user)
        _write_tutorial(s, u, initial_user)
        _write_actions(s, u, initial_user)
        _write_attributes(s, u, initial_user)
        _write_skills(s, u, initial_user)
        if initial_sequences:
            st = orm.SequencesState(user_id=u.id)
            s.add(st)
            st.first_activity_date = _parse_date(initial_sequences.get("first_activity_date"))
            st.last_active_date = _parse_date(initial_sequences.get("last_active_date"))
            st.consecutive_days = int(initial_sequences.get("consecutive_days", 0) or 0)
        s.commit()
    except Exception:
        s.rollback()
        raise
    finally:
        s.close()


def new_nickname(s: Session) -> str:
    """A nickname nobody has (src.domain.names)."""
    import random
    from src.domain.names import unique_nickname
    taken = set(s.execute(select(orm.User.nickname).where(orm.User.nickname.is_not(None))).scalars().all())
    return unique_nickname(random.Random(), taken)


def new_passcode(s: Session) -> str:
    import random
    from src.domain.names import unique_passcode
    taken = set(s.execute(select(orm.User.passcode).where(orm.User.passcode.is_not(None))).scalars().all())
    return unique_passcode(random.Random(), taken)


# ---------- auth ----------

def get_password_hash(username: str) -> str | None:
    """Stored hash for a username, or None when there is no such user."""
    s = SessionLocal()
    try:
        return s.execute(
            select(orm.User.password_hash).where(orm.User.username == username)
        ).scalar_one_or_none()
    finally:
        s.close()


def set_password_hash(username: str, password_hash: str) -> bool:
    s = SessionLocal()
    try:
        u = _get_user(s, username)
        if not u:
            return False
        u.password_hash = password_hash
        s.commit()
        return True
    except Exception:
        s.rollback()
        raise
    finally:
        s.close()


def create_session(username: str, token_hash: str, expires_at: datetime) -> bool:
    s = SessionLocal()
    try:
        u = _get_user(s, username)
        if not u:
            return False
        now = datetime.now()
        s.add(orm.Session(
            token_hash=token_hash, user_id=u.id,
            created_at=now, expires_at=expires_at, last_seen_at=now,
        ))
        s.commit()
        return True
    except Exception:
        s.rollback()
        raise
    finally:
        s.close()


def username_for_session(token_hash: str) -> str | None:
    """Resolve a session to its username, refusing expired ones.

    Touches `last_seen_at` so open sessions can be told apart later, and
    renews a session once half its life is gone: one in use never expires,
    so the app stays signed in across launches.
    """
    s = SessionLocal()
    try:
        row = s.execute(
            select(orm.Session, orm.User.username)
            .join(orm.User, orm.Session.user_id == orm.User.id)
            .where(orm.Session.token_hash == token_hash)
        ).first()
        if row is None:
            return None
        session, username = row
        now = datetime.now()
        if session.expires_at <= now:
            s.delete(session)
            s.commit()
            return None
        session.last_seen_at = now
        if session.expires_at - now < auth.SESSION_TTL / 2:
            session.expires_at = auth.session_expiry(now)
        s.commit()
        return username
    except Exception:
        s.rollback()
        raise
    finally:
        s.close()


def delete_session(token_hash: str) -> bool:
    s = SessionLocal()
    try:
        n = s.query(orm.Session).filter_by(token_hash=token_hash).delete()
        s.commit()
        return bool(n)
    except Exception:
        s.rollback()
        raise
    finally:
        s.close()


def purge_expired_sessions() -> int:
    s = SessionLocal()
    try:
        n = s.query(orm.Session).filter(orm.Session.expires_at <= datetime.now()).delete()
        s.commit()
        return int(n)
    except Exception:
        s.rollback()
        raise
    finally:
        s.close()


def delete_user_sessions(username: str) -> int:
    s = SessionLocal()
    try:
        u = _get_user(s, username)
        if not u:
            return 0
        n = s.query(orm.Session).filter_by(user_id=u.id).delete()
        s.commit()
        return int(n)
    except Exception:
        s.rollback()
        raise
    finally:
        s.close()


def session_info(token_hash: str) -> dict | None:
    """The account and the session behind a token, for the profile screen."""
    s = SessionLocal()
    try:
        row = s.execute(
            select(orm.Session, orm.User)
            .join(orm.User, orm.Session.user_id == orm.User.id)
            .where(orm.Session.token_hash == token_hash)
        ).first()
        if row is None:
            return None
        session, user = row
        active = s.execute(
            select(func.count())
            .select_from(orm.Session)
            .where(orm.Session.user_id == user.id, orm.Session.expires_at > datetime.now())
        ).scalar_one()
        return {
            "user_id": user.id,
            "username": user.username,
            "created_at": user.created_at.isoformat(),
            "email": user.email,
            "session": {
                "created_at": session.created_at.isoformat(),
                "expires_at": session.expires_at.isoformat(),
            },
            "active_sessions": int(active),
        }
    finally:
        s.close()


# ---------- rank claims ----------

def load_rank_claims(username: str) -> dict[str, int]:
    """{node_key: highest rank index already claimed}."""
    s = SessionLocal()
    try:
        u = _get_user(s, username)
        if not u:
            return {}
        rows = s.execute(select(orm.RankClaim).where(orm.RankClaim.user_id == u.id)).scalars().all()
        return {r.node_key: r.claimed_rank for r in rows}
    finally:
        s.close()


def set_rank_claim(username: str, node_key: str, claimed_rank: int) -> None:
    s = SessionLocal()
    try:
        u = _get_user(s, username)
        if not u:
            return
        row = s.get(orm.RankClaim, (u.id, node_key))
        if row is None:
            s.add(orm.RankClaim(user_id=u.id, node_key=node_key, claimed_rank=claimed_rank))
        else:
            row.claimed_rank = claimed_rank
        s.commit()
    except Exception:
        s.rollback()
        raise
    finally:
        s.close()


# ---------- password recovery ----------

class EmailTaken(ValueError):
    """Raised when another profile already uses the e-mail address."""


def get_email(username: str) -> str | None:
    s = SessionLocal()
    try:
        u = _get_user(s, username)
        return u.email if u else None
    finally:
        s.close()


def set_email(username: str, email: str | None) -> bool:
    s = SessionLocal()
    try:
        u = _get_user(s, username)
        if not u:
            return False
        if email:
            other = s.execute(select(orm.User.id).where(orm.User.email == email, orm.User.id != u.id)).first()
            if other:
                raise EmailTaken(email)
        u.email = email
        s.commit()
        return True
    except Exception:
        s.rollback()
        raise
    finally:
        s.close()


def recovery_target(login: str) -> tuple[str, str] | None:
    """(username, email) of the profile named by a username or an e-mail
    address, when it has an address to send to."""
    s = SessionLocal()
    try:
        row = s.execute(
            select(orm.User.username, orm.User.email)
            .where((orm.User.username == login) | (orm.User.email == login.lower()))
        ).first()
        if row is None or not row.email:
            return None
        return row.username, row.email
    finally:
        s.close()


def create_password_reset(username: str, token_hash: str, expires_at: datetime, cooldown_seconds: int) -> bool:
    """Record a reset link. False when the profile is gone or one was issued
    within the cooldown, so a form cannot be used to flood an inbox."""
    s = SessionLocal()
    try:
        u = _get_user(s, username)
        if not u:
            return False
        now = datetime.now()
        recent = s.execute(
            select(func.max(orm.PasswordReset.created_at)).where(orm.PasswordReset.user_id == u.id)
        ).scalar_one()
        if recent and (now - recent).total_seconds() < cooldown_seconds:
            return False
        s.query(orm.PasswordReset).filter(orm.PasswordReset.expires_at <= now).delete()
        s.add(orm.PasswordReset(token_hash=token_hash, user_id=u.id, created_at=now, expires_at=expires_at))
        s.commit()
        return True
    except Exception:
        s.rollback()
        raise
    finally:
        s.close()


def use_password_reset(token_hash: str, password_hash: str) -> str | None:
    """Spend a reset link: set the new hash, burn every open link of the
    profile and end all its sessions. Returns the username, or None when the
    link is unknown, used or expired."""
    s = SessionLocal()
    try:
        reset = s.get(orm.PasswordReset, token_hash)
        now = datetime.now()
        if reset is None or reset.used_at is not None or reset.expires_at <= now:
            return None
        u = s.get(orm.User, reset.user_id)
        u.password_hash = password_hash
        s.query(orm.PasswordReset).filter(
            orm.PasswordReset.user_id == u.id, orm.PasswordReset.used_at.is_(None)
        ).update({"used_at": now})
        s.query(orm.Session).filter_by(user_id=u.id).delete()
        s.commit()
        return u.username
    except Exception:
        s.rollback()
        raise
    finally:
        s.close()


# ---------- attribute tree ----------

_TREE_CACHE = None


def invalidate_attr_tree() -> None:
    """Forget the cached graph. Call after any change to nodes or links."""
    global _TREE_CACHE
    _TREE_CACHE = None


def load_attr_tree():
    """Load and cache the attribute graph. Returns a domain.attributes.Tree."""
    global _TREE_CACHE
    if _TREE_CACHE is not None:
        return _TREE_CACHE

    from src.domain.attributes import Tree, Node

    s = SessionLocal()
    try:
        node_rows = s.execute(select(orm.AttrNode).order_by(orm.AttrNode.id)).scalars().all()
        edge_rows = s.execute(select(orm.AttrEdge).order_by(orm.AttrEdge.id)).scalars().all()

        nodes_by_key: dict = {}
        id_to_key: dict[int, str] = {}
        for n in node_rows:
            nodes_by_key[n.key] = Node(
                id=n.id, key=n.key, name=n.name,
                half_life_hours=float(n.half_life_hours or 0),
                shop_group=bool(n.shop_group),
            )
            id_to_key[n.id] = n.key

        children: dict[str, list[tuple[str, float]]] = {}
        parents: dict[str, list[tuple[str, float, bool]]] = {}
        primary_parent: dict[str, str] = {}
        for e in edge_rows:
            pk, ck = id_to_key.get(e.parent_id), id_to_key.get(e.child_id)
            if pk is None or ck is None:
                continue
            children.setdefault(pk, []).append((ck, float(e.weight)))
            parents.setdefault(ck, []).append((pk, float(e.weight), bool(e.is_primary)))
            if e.is_primary:
                primary_parent[ck] = pk

        _TREE_CACHE = Tree(nodes_by_key=nodes_by_key, children=children,
                           primary_parent=primary_parent, parents=parents)
        return _TREE_CACHE
    finally:
        s.close()


# ---------- registering attributes ----------
#
# Every write here keeps the promise the engine makes: registering children never
# changes what a parent is worth at that moment. Each function validates through
# src.domain.attributes, writes in one transaction, then drops the cached graph.

def _node_row(s: Session, key: str) -> orm.AttrNode:
    n = s.execute(select(orm.AttrNode).where(orm.AttrNode.key == key)).scalar_one_or_none()
    if n is None:
        from src.domain.attributes import RegistrationError
        raise RegistrationError(f"unknown attribute '{key}'")
    return n


def _holds_data(s: Session, node_id: int) -> bool:
    for model in (orm.UserLeafScore, orm.ActionContribution):
        if s.execute(select(func.count()).select_from(model).where(model.leaf_id == node_id)).scalar():
            return True
    return False


def _settings_from(n: orm.AttrNode) -> dict:
    return {"half_life_hours": n.half_life_hours}


def subdivide_attribute(parent_key: str, children: list[tuple[str, str, float]]) -> dict:
    """A leaf becomes a parent. Each child inherits the leaf whole: every user's
    marks and rank, and every action contribution at the same weight.
    Since the parent is the weighted mean of identical children, its value — and
    how much each act moves it — is exactly what it was."""
    from src.domain.attributes import check_subdivide
    check_subdivide(load_attr_tree(), parent_key, children)
    s = SessionLocal()
    try:
        parent = _node_row(s, parent_key)
        new_ids = []
        for key, name, weight in children:
            n = orm.AttrNode(key=key, name=name, shop_group=False, **_settings_from(parent))
            s.add(n)
            s.flush()
            s.add(orm.AttrEdge(parent_id=parent.id, child_id=n.id, weight=weight, is_primary=True))
            new_ids.append(n.id)
        scores = s.execute(select(orm.UserLeafScore).where(orm.UserLeafScore.leaf_id == parent.id)).scalars().all()
        for row in scores:
            for cid in new_ids:
                s.add(orm.UserLeafScore(user_id=row.user_id, leaf_id=cid, marks=row.marks,
                                        last_updated_at=row.last_updated_at, rank_index=row.rank_index))
            s.delete(row)
        contribs = s.execute(select(orm.ActionContribution).where(orm.ActionContribution.leaf_id == parent.id)).scalars().all()
        for c in contribs:
            for cid in new_ids:
                s.add(orm.ActionContribution(action_name=c.action_name, leaf_id=cid, weight=c.weight))
            s.delete(c)
        s.commit()
        return {"children": len(new_ids), "scores": len(scores), "contributions": len(contribs)}
    except Exception:
        s.rollback()
        raise
    finally:
        s.close()
        invalidate_attr_tree()


def add_attribute_children(parent_key: str, children: list[tuple[str, str, float]]) -> dict:
    """More children for a node that already has some. Existing links are scaled
    by what the new weights leave, and each new child starts at the parent's
    current total for every user — so the parent does not move."""
    from src.domain.attributes import check_add, node_total, split_total, total_marks
    tree = load_attr_tree()
    room = check_add(tree, parent_key, children)
    now = datetime.now()
    s = SessionLocal()
    try:
        parent = _node_row(s, parent_key)
        sibling = _node_row(s, tree.children[parent_key][0][0])
        under = {tree.nodes_by_key[k].id: k for k in tree.leaves_by_key
                 if k in tree.descendants(parent_key)}
        by_user: dict[int, dict[str, float]] = {}
        for row in s.execute(select(orm.UserLeafScore).where(orm.UserLeafScore.leaf_id.in_(list(under)))).scalars():
            by_user.setdefault(row.user_id, {})[under[row.leaf_id]] = total_marks(row.marks, row.rank_index)
        s.execute(update(orm.AttrEdge).where(orm.AttrEdge.parent_id == parent.id)
                  .values(weight=orm.AttrEdge.weight * room).execution_options(synchronize_session=False))
        for key, name, weight in children:
            n = orm.AttrNode(key=key, name=name, shop_group=False, **_settings_from(sibling))
            s.add(n)
            s.flush()
            s.add(orm.AttrEdge(parent_id=parent.id, child_id=n.id, weight=weight, is_primary=True))
            for uid, totals in by_user.items():
                marks, rank_index = split_total(node_total(parent_key, totals, tree))
                s.add(orm.UserLeafScore(user_id=uid, leaf_id=n.id, marks=marks,
                                        last_updated_at=now, rank_index=rank_index))
        s.commit()
        return {"children": len(children), "scaled_by": round(room, 6), "users": len(by_user)}
    except Exception:
        s.rollback()
        raise
    finally:
        s.close()
        invalidate_attr_tree()


def link_attribute(parent_key: str, child_key: str, weight: float) -> dict:
    """A non-primary link, the way Força draws on peitoral. Nothing is rescaled:
    this is how an aggregate is assembled, and its weights reach 1 once every
    link is in. Returns the parent's weight total so far."""
    from src.domain.attributes import RegistrationError, check_link
    tree = load_attr_tree()
    check_link(tree, parent_key, child_key, weight)
    s = SessionLocal()
    try:
        parent, child = _node_row(s, parent_key), _node_row(s, child_key)
        if tree.is_leaf(parent_key) and _holds_data(s, parent.id):
            raise RegistrationError(f"'{parent_key}' holds scores or contributions; subdivide it instead")
        s.add(orm.AttrEdge(parent_id=parent.id, child_id=child.id, weight=weight, is_primary=False))
        s.commit()
        total = sum(w for _, w in tree.children.get(parent_key, [])) + weight
        return {"weight_total": round(total, 6)}
    except Exception:
        s.rollback()
        raise
    finally:
        s.close()
        invalidate_attr_tree()


def reweight_attribute(parent_key: str, weights: dict[str, float]) -> None:
    """Set every child's weight. Unlike the other operations this does move the
    parent: that is its purpose."""
    from src.domain.attributes import check_reweight
    tree = load_attr_tree()
    check_reweight(tree, parent_key, weights)
    s = SessionLocal()
    try:
        pid = tree.nodes_by_key[parent_key].id
        for child, w in weights.items():
            s.execute(update(orm.AttrEdge)
                      .where(orm.AttrEdge.parent_id == pid, orm.AttrEdge.child_id == tree.nodes_by_key[child].id)
                      .values(weight=w))
        s.commit()
    except Exception:
        s.rollback()
        raise
    finally:
        s.close()
        invalidate_attr_tree()


def create_root(key: str, name: str) -> None:
    """A parentless attribute, to hang an aggregate on."""
    from src.domain.attributes import RegistrationError
    s = SessionLocal()
    try:
        if s.execute(select(orm.AttrNode.id).where(orm.AttrNode.key == key)).first():
            raise RegistrationError(f"'{key}' already exists")
        s.add(orm.AttrNode(key=key, name=name, shop_group=False))
        s.commit()
    except Exception:
        s.rollback()
        raise
    finally:
        s.close()
        invalidate_attr_tree()


def code_for_parent(parent_key: str) -> dict:
    """The code a new action registered under `parent_key` would get.

    Read-only: reuses a class number when one is registered and otherwise names
    the next free one, but writes nothing — the migration that adds the action
    records them.
    """
    from src.domain.attributes import id_classes
    tree = load_attr_tree()
    c1_key, c2_key = id_classes(tree, parent_key)
    s = SessionLocal()
    try:
        c1_id = tree.nodes_by_key[c1_key].id
        c1 = s.execute(select(orm.IdClass1.code).where(orm.IdClass1.node_id == c1_id)).scalar_one_or_none()
        new_c1 = c1 is None
        if new_c1:
            used = {int(x) for x in s.execute(select(orm.IdClass1.code)).scalars()}
            c1 = f"{min(set(range(1, 100)) - used):02d}"
        if c2_key is None:
            c2, new_c2 = "00", False
        else:
            c2 = None if new_c1 else s.execute(
                select(orm.IdClass2.code).where(orm.IdClass2.class1_node_id == c1_id,
                                                orm.IdClass2.node_id == tree.nodes_by_key[c2_key].id)
            ).scalar_one_or_none()
            new_c2 = c2 is None
            if new_c2:
                used = {int(x) for x in s.execute(
                    select(orm.IdClass2.code).where(orm.IdClass2.class1_node_id == c1_id)).scalars()}
                c2 = f"{min(set(range(1, 100)) - used):02d}"
        prefix = f"5{c1}{c2}"
        taken = {int(x[5:]) for x in s.execute(
            select(orm.ActionTemplate.code).where(orm.ActionTemplate.code.like(prefix + "%"))).scalars()}
        position = min(set(range(1, 100)) - taken)
        return {"code": f"{prefix}{position:02d}", "class1": c1_key, "class2": c2_key,
                "new_class1": new_c1, "new_class2": new_c2}
    finally:
        s.close()


def load_action_contributions(action_name: str) -> list[tuple[int, str, float]]:
    """Return [(leaf_id, leaf_key, weight)] for the given action name (case-insensitive)."""
    if not action_name:
        return []
    s = SessionLocal()
    try:
        rows = s.execute(
            select(orm.ActionContribution, orm.AttrNode.key)
            .join(orm.AttrNode, orm.ActionContribution.leaf_id == orm.AttrNode.id)
            .where(orm.ActionContribution.action_name == action_name.strip().upper())
        ).all()
        return [(r[0].leaf_id, r[1], float(r[0].weight)) for r in rows]
    finally:
        s.close()


def load_all_contributions() -> dict[str, list[tuple[str, float]]]:
    """Return {action_name_upper: [(leaf_key, weight)]} for the entire catalog."""
    s = SessionLocal()
    try:
        rows = s.execute(
            select(orm.ActionContribution, orm.AttrNode.key)
            .join(orm.AttrNode, orm.ActionContribution.leaf_id == orm.AttrNode.id)
        ).all()
        out: dict[str, list[tuple[str, float]]] = {}
        for ac, leaf_key in rows:
            out.setdefault(ac.action_name, []).append((leaf_key, float(ac.weight)))
        for k in out:
            out[k].sort(key=lambda x: -x[1])
        return out
    finally:
        s.close()


def load_action_templates() -> dict[str, dict]:
    """Return {action_name_upper: {code, parent, tiers, type, diff, cost, token_cost,
    token_gain, log_only}}.

    Outer join: a log action is registered under no attribute, so its `parent` is
    None and an inner join would drop it from the catalog entirely.
    """
    s = SessionLocal()
    try:
        rows = s.execute(
            select(orm.ActionTemplate, orm.AttrNode.key)
            .outerjoin(orm.AttrNode, orm.ActionTemplate.parent_node_id == orm.AttrNode.id)
        ).all()
        return {
            t.action_name: {
                "code": t.code,
                "parent": parent_key,
                "tiers": t.tiers,
                "type": int(t.type),
                "diff": int(t.diff),
                "cost": int(t.cost),
                "token_cost": int(t.token_cost),
                "token_gain": int(t.token_gain),
                "log_only": bool(t.log_only),
                "author": t.author,
            }
            for t, parent_key in rows
        }
    finally:
        s.close()


def _lookup_template_field(column, action_name: str) -> int:
    name = str(action_name or "").upper()
    if not name:
        return 0
    s = SessionLocal()
    try:
        row = s.execute(
            select(column).where(orm.ActionTemplate.action_name == name)
        ).scalar_one_or_none()
        return int(row or 0)
    finally:
        s.close()


def lookup_token_cost(action_name: str) -> int:
    """Tokens an execution of this action spends, or 0 without a template."""
    return _lookup_template_field(orm.ActionTemplate.token_cost, action_name)


def lookup_token_gain(action_name: str) -> int:
    """Tokens an execution of this action releases, or 0 without a template."""
    return _lookup_template_field(orm.ActionTemplate.token_gain, action_name)


def get_user_leaf_scores(username: str) -> dict[str, dict]:
    """Returns {leaf_key: {'marks': float, 'rank_index': int, 'last_updated_at', 'leaf_id'}}."""
    s = SessionLocal()
    try:
        u = _get_user(s, username)
        if not u:
            return {}
        rows = s.execute(
            select(orm.UserLeafScore, orm.AttrNode.key)
            .join(orm.AttrNode, orm.UserLeafScore.leaf_id == orm.AttrNode.id)
            .where(orm.UserLeafScore.user_id == u.id)
        ).all()
        return {
            key: {
                "marks": float(ls.marks),
                "rank_index": int(ls.rank_index or 0),
                "last_updated_at": ls.last_updated_at,
                "leaf_id": ls.leaf_id,
            }
            for ls, key in rows
        }
    finally:
        s.close()


def upsert_user_leaf_score(username: str, leaf_id: int, marks: float, last_updated_at: datetime, rank_index: int = 0) -> None:
    s = SessionLocal()
    try:
        u = _get_user(s, username)
        if not u:
            return
        existing = s.execute(
            select(orm.UserLeafScore).where(
                orm.UserLeafScore.user_id == u.id,
                orm.UserLeafScore.leaf_id == int(leaf_id),
            )
        ).scalar_one_or_none()
        if existing is None:
            s.add(orm.UserLeafScore(
                user_id=u.id, leaf_id=int(leaf_id),
                marks=float(marks), last_updated_at=last_updated_at,
                rank_index=int(rank_index),
            ))
        else:
            existing.marks = float(marks)
            existing.last_updated_at = last_updated_at
            existing.rank_index = int(rank_index)
        s.commit()
    except Exception:
        s.rollback()
        raise
    finally:
        s.close()


def replace_leaf_scores(username: str, rows: list[tuple[str, float, int]], now: datetime) -> None:
    """Every leaf score of the profile becomes `rows` — (leaf key, marks,
    rank index) — and nothing else: what mounting a save does. Keys the graph
    does not know are dropped."""
    s = SessionLocal()
    try:
        u = _get_user(s, username)
        if not u:
            return
        ids = dict(s.execute(select(orm.AttrNode.key, orm.AttrNode.id)).all())
        s.query(orm.UserLeafScore).filter_by(user_id=u.id).delete()
        s.flush()
        for key, marks, rank_index in rows:
            if key in ids:
                s.add(orm.UserLeafScore(user_id=u.id, leaf_id=ids[key], marks=float(marks),
                                        last_updated_at=now, rank_index=int(rank_index)))
        s.commit()
    except Exception:
        s.rollback()
        raise
    finally:
        s.close()


def replace_rank_claims(username: str, claims: dict[str, int]) -> None:
    s = SessionLocal()
    try:
        u = _get_user(s, username)
        if not u:
            return
        s.query(orm.RankClaim).filter_by(user_id=u.id).delete()
        s.flush()
        for key, rank in claims.items():
            s.add(orm.RankClaim(user_id=u.id, node_key=str(key)[:64], claimed_rank=int(rank)))
        s.commit()
    except Exception:
        s.rollback()
        raise
    finally:
        s.close()


# ---------- user attributes and patches ----------
#
# The rules live in src.domain.user_attributes; these functions only load and
# write. Patches are rows in `actions`, so creating one must not go through
# save_user: the whole patch is written here in one transaction.

def _user_attr_dicts(s: Session, user_id: int) -> list[dict]:
    rows = s.execute(select(orm.UserAttribute).where(orm.UserAttribute.user_id == user_id)).scalars().all()
    return [
        {"id": r.id, "parent_id": r.parent_id, "name": r.name, "marks": float(r.marks),
         "rank_index": int(r.rank_index), "last_updated_at": r.last_updated_at}
        for r in rows
    ]


def load_user_attributes(username: str) -> list[dict]:
    s = SessionLocal()
    try:
        u = _get_user(s, username)
        return _user_attr_dicts(s, u.id) if u else []
    finally:
        s.close()


def load_patch_links(username: str) -> dict[str, dict[int, float]]:
    """{patch_action_id: {user_attribute_id: weight}}."""
    s = SessionLocal()
    try:
        u = _get_user(s, username)
        if not u:
            return {}
        out: dict[str, dict[int, float]] = {}
        rows = s.execute(select(orm.PatchAttribute).where(orm.PatchAttribute.user_id == u.id)).scalars()
        for r in rows:
            out.setdefault(r.patch_action_id, {})[r.user_attribute_id] = float(r.weight)
        return out
    finally:
        s.close()


def _normalized_attribute_name(name) -> str:
    from src.domain.user_attributes import PatchError

    name = " ".join(str(name or "").split())
    if not name or len(name) > 64:
        raise PatchError("attribute name must be 1-64 characters")
    return name


def _attribute_by_name(s: Session, u: orm.User, name: str, exclude_id: int | None = None):
    """The user's attribute with this name, or None. The column's collation decides
    equality, the same one the unique key uses — so 'Física' and 'FISICA' are one
    attribute, which a comparison in Python would miss."""
    query = select(orm.UserAttribute).where(orm.UserAttribute.user_id == u.id,
                                            orm.UserAttribute.name == name)
    if exclude_id is not None:
        query = query.where(orm.UserAttribute.id != exclude_id)
    return s.execute(query).scalars().first()


def _checked_attribute_name(s: Session, u: orm.User, name, exclude_id: int | None = None) -> str:
    from src.domain.user_attributes import PatchError

    name = _normalized_attribute_name(name)
    if _attribute_by_name(s, u, name, exclude_id) is not None:
        raise PatchError(f"attribute '{name}' already exists", 409)
    return name


def _ensure_attribute_path(s: Session, u: orm.User, labels: list, now: datetime) -> list[dict]:
    """Resolve a suggestion's path — ["Ciências naturais", "Física"] — into the
    user's own attributes, creating only what is missing. Returns one entry per
    level, each with `created`, the last one being the leaf the caller wants.

    Two rules, both deliberate. An attribute the user already has by that name
    **is** that attribute wherever it sits: it is reused in place and never moved,
    because moving one carries its marks and changes what its old parent means —
    that stays an explicit PATCH by the user. And an ancestor is created only when
    something below it has to be created, so picking a field the user already has
    does not leave an empty branch above it.
    """
    from src.domain.user_attributes import PatchError

    names = [_normalized_attribute_name(x) for x in (labels or [])]
    if not names:
        raise PatchError("path must name at least one attribute")
    if len(names) > 4:
        raise PatchError("path is at most 4 levels deep")
    rows = [_attribute_by_name(s, u, n) for n in names]
    # start at the deepest level the user already has: that one is reused where it
    # is, and only what hangs below it is created. Nothing exists -> build it whole.
    deepest = max((i for i, r in enumerate(rows) if r is not None), default=-1)
    start = max(deepest, 0)
    names, rows = names[start:], rows[start:]

    out, parent_id = [], None
    for name, row in zip(names, rows):
        if row is None:
            row = _insert_user_attribute(s, u, name, parent_id, now)
            created = True
        else:
            created = False
        out.append({"id": row.id, "name": row.name, "parent_id": row.parent_id,
                    "created": created})
        parent_id = row.id
    return out


def _owned_attribute_ids(s: Session, u: orm.User, raw_ids: list) -> list[int]:
    from src.domain.user_attributes import PatchError

    known = {r[0] for r in s.execute(select(orm.UserAttribute.id).where(orm.UserAttribute.user_id == u.id))}
    ids: list[int] = []
    for raw in raw_ids or []:
        try:
            aid = int(raw)
        except (TypeError, ValueError):
            raise PatchError(f"attribute {raw!r} not found", 404)
        if aid not in known:
            raise PatchError(f"attribute {aid} not found", 404)
        ids.append(aid)
    return ids


def _insert_user_attribute(s: Session, u: orm.User, name, parent_id: int | None, now: datetime) -> orm.UserAttribute:
    from src.domain.user_attributes import PatchError, children_of, new_child_start

    name = _checked_attribute_name(s, u, name)
    fields = {"marks": 0.0, "rank_index": 0}
    if parent_id is not None:
        attrs = _user_attr_dicts(s, u.id)
        by_id = {a["id"]: a for a in attrs}
        if parent_id not in by_id:
            raise PatchError(f"attribute {parent_id} not found", 404)
        fields, inherits = new_child_start(by_id[parent_id], by_id, children_of(attrs))
        if inherits:
            parent = s.get(orm.UserAttribute, parent_id)
            parent.marks, parent.rank_index, parent.last_updated_at = 0.0, 0, now
    row = orm.UserAttribute(user_id=u.id, parent_id=parent_id, name=name, created_at=now,
                            last_updated_at=now, **fields)
    s.add(row)
    s.flush()
    return row


def create_user_attribute(username: str, name: str, parent_id: int | None = None) -> dict:
    now = datetime.now()
    s = SessionLocal()
    try:
        u = _get_user(s, username)
        row = _insert_user_attribute(s, u, name, parent_id, now)
        s.commit()
        return {"id": row.id, "name": row.name, "parent_id": row.parent_id}
    except Exception:
        s.rollback()
        raise
    finally:
        s.close()


def create_user_attribute_path(username: str, labels: list) -> dict:
    """Create a suggestion's whole path at once, reusing what the user already has.
    The answer is the leaf, plus the `chain` that reached it."""
    now = datetime.now()
    s = SessionLocal()
    try:
        u = _get_user(s, username)
        chain = _ensure_attribute_path(s, u, labels, now)
        s.commit()
        leaf = chain[-1]
        return {"id": leaf["id"], "name": leaf["name"], "parent_id": leaf["parent_id"],
                "chain": chain}
    except Exception:
        s.rollback()
        raise
    finally:
        s.close()


def create_patch(username: str, base_action_id: str, name: str,
                 attribute_ids: list, new_attributes: list) -> dict:
    """Pay the base's price, create the new attributes, the patch action and its
    links, all in one transaction."""
    from src.domain.user_attributes import MAX_PATCHES, PatchError, patch_label, patch_name

    now = datetime.now()
    s = SessionLocal()
    try:
        u = _get_user(s, username)
        base = s.execute(select(orm.Action).where(
            orm.Action.user_id == u.id, orm.Action.action_id == base_action_id)).scalar_one_or_none()
        if base is None or base.deleted:
            raise PatchError(f"action {base_action_id} not found", 404)
        if base.base_action_id:
            raise PatchError("a patch cannot be the base of another patch")

        label = patch_label(name)
        full_name = patch_name(base.name, label)

        siblings = s.execute(select(orm.Action).where(
            orm.Action.user_id == u.id, orm.Action.base_action_id == base.action_id)).scalars().all()
        if any(r.name == full_name for r in siblings):
            raise PatchError(f"patch '{label}' already exists on {base.name}", 409)
        used = {r.action_id[len(base.action_id):] for r in siblings}
        free = [n for n in range(1, MAX_PATCHES + 1) if f"{n:02d}" not in used]
        if not free:
            raise PatchError(f"{base.name} already has {MAX_PATCHES} patches", 409)
        patch_id = f"{base.action_id}{free[0]:02d}"

        ids = _owned_attribute_ids(s, u, attribute_ids)
        for spec in new_attributes or []:
            if isinstance(spec, dict) and spec.get("path"):
                # a suggestion: its whole path, in this same transaction, and the
                # patch trains the leaf
                ids.append(_ensure_attribute_path(s, u, spec["path"], now)[-1]["id"])
                continue
            if isinstance(spec, dict):
                parent = spec.get("parent_id")
                row = _insert_user_attribute(s, u, spec.get("name"), int(parent) if parent is not None else None, now)
            else:
                row = _insert_user_attribute(s, u, spec, None, now)
            ids.append(row.id)
        ids = list(dict.fromkeys(ids))
        if _base_is_log(s, base.name):
            # leisure is logged, not trained: the patch separates the entries in the
            # ledger — "REDES SOCIAIS · TRABALHO" — and moves no attribute
            if ids:
                raise PatchError(f"{base.name} is logged, not trained: its patches train no attribute")
        elif not ids:
            raise PatchError("a patch needs at least one attribute")

        cost = int(s.execute(select(orm.ActionTemplate.cost).where(
            orm.ActionTemplate.action_name == base.name)).scalar_one_or_none() or 0)
        state = s.get(orm.UserState, u.id)
        have = int(state.build_points) if state else 0
        if have < cost:
            raise PatchError(f"insufficient points (have {have}, need {cost})")
        if state:
            state.build_points = have - cost

        s.add(orm.Action(
            user_id=u.id, action_id=patch_id, name=full_name, type=base.type, diff=base.diff,
            value=0, max_value=0, score=0, deleted=False,
            token_cost=base.token_cost, token_gain=base.token_gain,
            base_action_id=base.action_id,
        ))
        for aid in ids:
            s.add(orm.PatchAttribute(user_id=u.id, patch_action_id=patch_id, user_attribute_id=aid))
        s.commit()
        return {"id": patch_id, "name": full_name, "base_action_id": base.action_id,
                "attribute_ids": ids, "cost": cost, "build_points": have - cost}
    except Exception:
        s.rollback()
        raise
    finally:
        s.close()


def _owned_attribute(s: Session, u: orm.User, attr_id: int) -> orm.UserAttribute:
    from src.domain.user_attributes import PatchError

    row = s.get(orm.UserAttribute, attr_id)
    if row is None or row.user_id != u.id:
        raise PatchError(f"attribute {attr_id} not found", 404)
    return row


def _base_name(s: Session, u: orm.User, patch: orm.Action) -> str:
    """The catalog name a patch runs on — what carries the tiers, the tokens and
    the log_only mark."""
    if not patch.base_action_id:
        return patch.name
    return s.execute(select(orm.Action.name).where(
        orm.Action.user_id == u.id, orm.Action.action_id == patch.base_action_id)).scalar_one_or_none() or ""


def _base_is_log(s: Session, base_name: str) -> bool:
    """A log action trains nothing, and neither does a patch of one."""
    return bool(s.execute(select(orm.ActionTemplate.log_only).where(
        orm.ActionTemplate.action_name == base_name)).scalar_one_or_none())


def _owned_patch(s: Session, u: orm.User, patch_id: str) -> orm.Action:
    from src.domain.user_attributes import PatchError

    row = s.execute(select(orm.Action).where(
        orm.Action.user_id == u.id, orm.Action.action_id == patch_id)).scalar_one_or_none()
    if row is None or row.deleted or not row.base_action_id:
        raise PatchError(f"patch {patch_id} not found", 404)
    return row


def _patch_link(s: Session, u: orm.User, patch_id: str, attr_id: int) -> orm.PatchAttribute:
    from src.domain.user_attributes import PatchError

    _owned_patch(s, u, patch_id)
    link = s.get(orm.PatchAttribute, (u.id, patch_id, attr_id))
    if link is None:
        raise PatchError(f"patch {patch_id} does not train attribute {attr_id}", 404)
    return link


def rename_user_attribute(username: str, attr_id: int, name) -> dict:
    s = SessionLocal()
    try:
        u = _get_user(s, username)
        row = _owned_attribute(s, u, attr_id)
        row.name = _checked_attribute_name(s, u, name, exclude_id=attr_id)
        s.commit()
        return {"id": row.id, "name": row.name, "parent_id": row.parent_id}
    except Exception:
        s.rollback()
        raise
    finally:
        s.close()


def move_user_attribute(username: str, attr_id: int, parent_id: int | None) -> dict:
    """Put an attribute under another, or make it a root. Its marks go with it; a
    parent it leaves without children keeps its total."""
    from src.domain.user_attributes import check_move, children_of, left_behind

    now = datetime.now()
    s = SessionLocal()
    try:
        u = _get_user(s, username)
        attrs = _user_attr_dicts(s, u.id)
        by_id = {a["id"]: a for a in attrs}
        kids = children_of(attrs)
        check_move(attr_id, parent_id, by_id, kids)
        row = _owned_attribute(s, u, attr_id)
        if row.parent_id != parent_id:
            kept = left_behind(attr_id, by_id, kids)
            if kept is not None:
                old = s.get(orm.UserAttribute, row.parent_id)
                old.marks, old.rank_index = kept
                old.last_updated_at = now
            row.parent_id = parent_id
            s.commit()
        return {"id": row.id, "name": row.name, "parent_id": row.parent_id}
    except Exception:
        s.rollback()
        raise
    finally:
        s.close()


def rename_patch(username: str, patch_id: str, name) -> dict:
    """Only the part after the base's name changes; the id and the links stay."""
    from src.domain.user_attributes import PATCH_SEPARATOR, PatchError, patch_label, patch_name

    s = SessionLocal()
    try:
        u = _get_user(s, username)
        row = _owned_patch(s, u, patch_id)
        base = s.execute(select(orm.Action).where(
            orm.Action.user_id == u.id, orm.Action.action_id == row.base_action_id)).scalar_one_or_none()
        base_name = base.name if base else row.name.split(PATCH_SEPARATOR)[0]
        label = patch_label(name)
        full_name = patch_name(base_name, label)
        taken = s.execute(select(orm.Action.action_id).where(
            orm.Action.user_id == u.id, orm.Action.base_action_id == row.base_action_id,
            orm.Action.name == full_name, orm.Action.action_id != patch_id)).first()
        if taken:
            raise PatchError(f"patch '{label}' already exists on {base_name}", 409)
        row.name = full_name
        s.commit()
        return {"id": row.action_id, "name": row.name}
    except Exception:
        s.rollback()
        raise
    finally:
        s.close()


def set_patch_attributes(username: str, patch_id: str, attribute_ids: list) -> dict:
    """Replace the attributes a patch trains. A link it keeps keeps its weight, a new
    one starts at 1, and a dropped attribute stops receiving the patch's marks."""
    from src.domain.user_attributes import PatchError

    s = SessionLocal()
    try:
        u = _get_user(s, username)
        patch = _owned_patch(s, u, patch_id)
        ids = list(dict.fromkeys(_owned_attribute_ids(s, u, attribute_ids)))
        if ids and _base_is_log(s, _base_name(s, u, patch)):
            raise PatchError("this action is logged, not trained: its patches train no attribute")
        links = {
            r.user_attribute_id: r
            for r in s.execute(select(orm.PatchAttribute).where(
                orm.PatchAttribute.user_id == u.id, orm.PatchAttribute.patch_action_id == patch_id)).scalars()
        }
        for aid, link in links.items():
            if aid not in ids:
                s.delete(link)
        for aid in ids:
            if aid not in links:
                s.add(orm.PatchAttribute(user_id=u.id, patch_action_id=patch_id, user_attribute_id=aid, weight=1.0))
        s.commit()
        return {"id": patch_id, "attribute_ids": ids}
    except Exception:
        s.rollback()
        raise
    finally:
        s.close()


def set_patch_link_weight(username: str, patch_id: str, attr_id: int, weight) -> dict:
    from src.domain.user_attributes import link_weight

    s = SessionLocal()
    try:
        u = _get_user(s, username)
        link = _patch_link(s, u, patch_id, attr_id)
        link.weight = link_weight(weight)
        s.commit()
        return {"id": patch_id, "attribute_id": attr_id, "weight": link.weight}
    except Exception:
        s.rollback()
        raise
    finally:
        s.close()


def unlink_patch_attribute(username: str, patch_id: str, attr_id: int) -> dict:
    s = SessionLocal()
    try:
        u = _get_user(s, username)
        s.delete(_patch_link(s, u, patch_id, attr_id))
        s.commit()
        return {"ok": True, "id": patch_id, "attribute_id": attr_id}
    except Exception:
        s.rollback()
        raise
    finally:
        s.close()


def save_user_attribute_scores(username: str, updates: dict[int, tuple[float, int]], now: datetime) -> None:
    s = SessionLocal()
    try:
        u = _get_user(s, username)
        for aid, (marks, rank_index) in updates.items():
            s.execute(
                update(orm.UserAttribute)
                .where(orm.UserAttribute.id == aid, orm.UserAttribute.user_id == u.id)
                .values(marks=marks, rank_index=rank_index, last_updated_at=now)
                .execution_options(synchronize_session=False)
            )
        s.commit()
    except Exception:
        s.rollback()
        raise
    finally:
        s.close()


# ---------- marks ----------

def load_mark_window(username: str, engine_action_id: str, since: datetime) -> list[dict]:
    """Events of one action's window after `since`, oldest first: [{amount, marks}]."""
    s = SessionLocal()
    try:
        u = _get_user(s, username)
        if not u:
            return []
        rows = s.execute(
            select(orm.MarkEvent.amount, orm.MarkEvent.marks)
            .where(orm.MarkEvent.user_id == u.id,
                   orm.MarkEvent.engine_action_id == engine_action_id,
                   orm.MarkEvent.acted_at > since)
            .order_by(orm.MarkEvent.acted_at, orm.MarkEvent.id)
        ).all()
        return [{"amount": float(a), "marks": int(m)} for a, m in rows]
    finally:
        s.close()


def record_mark_event(username: str, engine_action_id: str, action_id: str, acted_at: datetime,
                      option_index: int, amount: float, marks: int) -> int:
    """Writes the event and returns its id."""
    s = SessionLocal()
    try:
        u = _get_user(s, username)
        ev = orm.MarkEvent(user_id=u.id, engine_action_id=engine_action_id, action_id=action_id,
                           acted_at=acted_at, option_index=int(option_index),
                           amount=float(amount), marks=int(marks))
        s.add(ev)
        s.commit()
        return int(ev.id)
    except Exception:
        s.rollback()
        raise
    finally:
        s.close()


def lose_marks(username: str, rule: dict, now: datetime | None = None) -> int:
    """Take progress marks away from every attribute a user has — the default graph
    and their own — never a rank. Returns how many rows changed.

    Nothing calls this yet: it is where a trigger (the end of a journey stage, a soft
    reset, time passing) plugs in. See attributes.lose_progress for the rules.
    """
    from src.domain.attributes import lose_progress
    from src.domain.user_attributes import CUSTOM_HALF_LIFE_HOURS

    now = now or datetime.now()
    tree = load_attr_tree()
    s = SessionLocal()
    try:
        u = _get_user(s, username)
        if not u:
            return 0
        changed = 0
        leaf_rows = s.execute(select(orm.UserLeafScore).where(orm.UserLeafScore.user_id == u.id)).scalars()
        for row in leaf_rows:
            leaf = tree.leaves_by_id.get(row.leaf_id)
            left = lose_progress(float(row.marks), rule, row.last_updated_at, now,
                                 leaf.half_life_hours if leaf else 0.0)
            if abs(left - row.marks) > 1e-12:
                row.marks, row.last_updated_at = left, now
                changed += 1
        attr_rows = s.execute(select(orm.UserAttribute).where(orm.UserAttribute.user_id == u.id)).scalars()
        for row in attr_rows:
            left = lose_progress(float(row.marks), rule, row.last_updated_at, now, CUSTOM_HALF_LIFE_HOURS)
            if abs(left - row.marks) > 1e-12:
                row.marks, row.last_updated_at = left, now
                changed += 1
        s.commit()
        return changed
    except Exception:
        s.rollback()
        raise
    finally:
        s.close()


# ---------- taking an act back ----------

def find_mark_event(username: str, action_id: str, at: datetime, marks: int, slack_seconds: int = 300) -> int | None:
    """The event an act wrote, for a log that predates `logs.undo`: the one of
    that action, worth those marks, closest to the log's time."""
    from datetime import timedelta

    s = SessionLocal()
    try:
        u = _get_user(s, username)
        if not u:
            return None
        rows = s.execute(
            select(orm.MarkEvent.id, orm.MarkEvent.acted_at)
            .where(orm.MarkEvent.user_id == u.id,
                   orm.MarkEvent.action_id == action_id,
                   orm.MarkEvent.marks == int(marks),
                   orm.MarkEvent.acted_at >= at - timedelta(seconds=slack_seconds),
                   orm.MarkEvent.acted_at <= at + timedelta(seconds=slack_seconds))
        ).all()
        if not rows:
            return None
        return int(min(rows, key=lambda r: abs((r[1] - at).total_seconds()))[0])
    finally:
        s.close()


def take_back_marks(username: str, mark_event_id: int | None, leaves: dict[int, float],
                    custom: dict[int, float]) -> dict:
    """Removes an act's mark event and subtracts what it gave each leaf of the
    graph and each of the profile's own attributes, ranks included: an act that
    is taken back never happened. One transaction. Returns the names touched,
    with the marks taken: {"leaves": [{key, name, marks}], "custom": [...]}."""
    from src.domain.attributes import split_total, total_marks

    s = SessionLocal()
    try:
        u = _get_user(s, username)
        if not u:
            return {"leaves": [], "custom": []}
        if mark_event_id:
            s.query(orm.MarkEvent).filter_by(id=int(mark_event_id), user_id=u.id).delete()
        out_leaves, out_custom = [], []
        for leaf_id, amount in leaves.items():
            row = s.execute(select(orm.UserLeafScore).where(
                orm.UserLeafScore.user_id == u.id, orm.UserLeafScore.leaf_id == int(leaf_id))).scalar_one_or_none()
            if row is None:
                continue
            row.marks, row.rank_index = split_total(total_marks(float(row.marks), int(row.rank_index)) - float(amount))
            node = s.get(orm.AttrNode, int(leaf_id))
            if node is not None:
                out_leaves.append({"key": node.key, "name": node.name, "marks": float(amount)})
        for attr_id, amount in custom.items():
            row = s.execute(select(orm.UserAttribute).where(
                orm.UserAttribute.user_id == u.id, orm.UserAttribute.id == int(attr_id))).scalar_one_or_none()
            if row is None:
                continue
            row.marks, row.rank_index = split_total(total_marks(float(row.marks), int(row.rank_index)) - float(amount))
            out_custom.append({"id": row.id, "name": row.name, "marks": float(amount)})
        s.commit()
        return {"leaves": out_leaves, "custom": out_custom}
    except Exception:
        s.rollback()
        raise
    finally:
        s.close()
