"""Storage for structured JSON journal documents (`journal_docs`) and live
token-history aggregation (`logs` grouped by day).
"""
from __future__ import annotations

import re
from datetime import datetime, timedelta

from sqlalchemy import select

from src.domain.agenda import slot_mark
from src.infrastructure import orm
from src.infrastructure.db import SessionLocal
from src.infrastructure.repos import _get_user


class JournalError(ValueError):
    def __init__(self, message: str, status: int = 400):
        super().__init__(message)
        self.status = status


_KEY_RE = re.compile(r"^[a-z0-9_]{1,64}$")
CATEGORIES = ("registros", "rotina", "notas", "sistema")


def _now() -> datetime:
    return datetime.now().replace(microsecond=0)


def _iso(d) -> str | None:
    if d is None:
        return None
    return d.isoformat(timespec="seconds") if isinstance(d, datetime) else d.isoformat()


def _user(s, username: str) -> orm.User:
    u = _get_user(s, username)
    if not u:
        raise JournalError(f"user '{username}' not found", 404)
    return u


def _clean_key(raw: str) -> str:
    key = str(raw or "").strip().lower().replace("-", "_")
    if not _KEY_RE.match(key):
        raise JournalError("doc_key must be lowercase letters, digits or underscores")
    return key


def _count_items(payload: dict) -> int:
    items = payload.get("items") if isinstance(payload, dict) else None
    return len(items) if isinstance(items, list) else 0


def _meta(row: orm.JournalDoc) -> dict:
    return {
        "doc_key": row.doc_key,
        "title": row.title,
        "category": row.category,
        "item_count": row.item_count,
        "updated_at": _iso(row.updated_at),
    }


def list_docs(username: str, category: str | None = None) -> list[dict]:
    s = SessionLocal()
    try:
        u = _user(s, username)
        q = select(orm.JournalDoc).where(orm.JournalDoc.user_id == u.id)
        if category:
            q = q.where(orm.JournalDoc.category == category)
        rows = s.execute(q.order_by(orm.JournalDoc.category.asc(), orm.JournalDoc.title.asc())).scalars().all()
        return [_meta(r) for r in rows]
    finally:
        s.close()


def get_doc(username: str, doc_key: str) -> dict:
    key = _clean_key(doc_key)
    s = SessionLocal()
    try:
        u = _user(s, username)
        row = s.execute(
            select(orm.JournalDoc).where(orm.JournalDoc.user_id == u.id, orm.JournalDoc.doc_key == key)
        ).scalar_one_or_none()
        if not row:
            raise JournalError(f"document '{key}' not found", 404)
        return {**_meta(row), "payload": row.payload}
    finally:
        s.close()


def put_doc(username: str, doc_key: str, title: str, category: str, payload: dict) -> dict:
    key = _clean_key(doc_key)
    clean_title = " ".join(str(title or key).split())[:128] or key
    cat = category if category in CATEGORIES else "notas"
    if not isinstance(payload, dict):
        raise JournalError("payload must be a JSON object")
    s = SessionLocal()
    try:
        u = _user(s, username)
        row = s.execute(
            select(orm.JournalDoc).where(orm.JournalDoc.user_id == u.id, orm.JournalDoc.doc_key == key)
        ).scalar_one_or_none()
        now = _now()
        count = _count_items(payload)
        if row:
            row.title = clean_title
            row.category = cat
            row.payload = payload
            row.item_count = count
            row.updated_at = now
        else:
            row = orm.JournalDoc(
                user_id=u.id,
                doc_key=key,
                title=clean_title,
                category=cat,
                payload=payload,
                item_count=count,
                updated_at=now,
            )
            s.add(row)
        s.commit()
        return {**_meta(row), "payload": row.payload}
    except Exception:
        s.rollback()
        raise
    finally:
        s.close()


def append_doc_item(username: str, doc_key: str, item: dict, *, prepend: bool = True,
                    default_title: str | None = None, default_category: str = "notas") -> dict:
    """Add an item to a list-based JSON journal doc (creates the doc if absent)."""
    key = _clean_key(doc_key)
    if not isinstance(item, dict):
        raise JournalError("item must be a JSON object")
    s = SessionLocal()
    try:
        u = _user(s, username)
        row = s.execute(
            select(orm.JournalDoc).where(orm.JournalDoc.user_id == u.id, orm.JournalDoc.doc_key == key)
        ).scalar_one_or_none()
        now = _now()
        if row is None:
            payload = {"kind": key, "items": [item]}
            row = orm.JournalDoc(
                user_id=u.id,
                doc_key=key,
                title=default_title or key.replace("_", " ").title(),
                category=default_category if default_category in CATEGORIES else "notas",
                payload=payload,
                item_count=1,
                updated_at=now,
            )
            s.add(row)
        else:
            payload = dict(row.payload or {})
            items = list(payload.get("items") or [])
            if prepend:
                items.insert(0, item)
            else:
                items.append(item)
            payload["items"] = items
            row.payload = payload
            row.item_count = len(items)
            row.updated_at = now
        s.commit()
        return {**_meta(row), "payload": row.payload}
    except Exception:
        s.rollback()
        raise
    finally:
        s.close()


def update_doc_item(username: str, doc_key: str, index: int, patch: dict) -> dict:
    key = _clean_key(doc_key)
    s = SessionLocal()
    try:
        u = _user(s, username)
        row = s.execute(
            select(orm.JournalDoc).where(orm.JournalDoc.user_id == u.id, orm.JournalDoc.doc_key == key)
        ).scalar_one_or_none()
        if not row:
            raise JournalError(f"document '{key}' not found", 404)
        payload = dict(row.payload or {})
        items = list(payload.get("items") or [])
        if not (0 <= index < len(items)):
            raise JournalError("item index out of range", 404)
        cur = dict(items[index]) if isinstance(items[index], dict) else {"text": str(items[index])}
        cur.update(patch or {})
        items[index] = cur
        payload["items"] = items
        row.payload = payload
        row.item_count = len(items)
        row.updated_at = _now()
        s.commit()
        return {**_meta(row), "payload": row.payload}
    except Exception:
        s.rollback()
        raise
    finally:
        s.close()


def delete_doc_item(username: str, doc_key: str, index: int) -> dict:
    key = _clean_key(doc_key)
    s = SessionLocal()
    try:
        u = _user(s, username)
        row = s.execute(
            select(orm.JournalDoc).where(orm.JournalDoc.user_id == u.id, orm.JournalDoc.doc_key == key)
        ).scalar_one_or_none()
        if not row:
            raise JournalError(f"document '{key}' not found", 404)
        payload = dict(row.payload or {})
        items = list(payload.get("items") or [])
        if not (0 <= index < len(items)):
            raise JournalError("item index out of range", 404)
        items.pop(index)
        payload["items"] = items
        row.payload = payload
        row.item_count = len(items)
        row.updated_at = _now()
        s.commit()
        return {**_meta(row), "payload": row.payload}
    except Exception:
        s.rollback()
        raise
    finally:
        s.close()


def delete_doc(username: str, doc_key: str) -> None:
    key = _clean_key(doc_key)
    s = SessionLocal()
    try:
        u = _user(s, username)
        row = s.execute(
            select(orm.JournalDoc).where(orm.JournalDoc.user_id == u.id, orm.JournalDoc.doc_key == key)
        ).scalar_one_or_none()
        if not row:
            raise JournalError(f"document '{key}' not found", 404)
        s.delete(row)
        s.commit()
    except Exception:
        s.rollback()
        raise
    finally:
        s.close()


def live_token_history(username: str) -> dict:
    """Group live Evove logs by date with per-action token deltas and v/vv marks."""
    s = SessionLocal()
    try:
        u = _user(s, username)
        state = s.execute(select(orm.UserState).where(orm.UserState.user_id == u.id)).scalar_one_or_none()
        seq = s.execute(select(orm.SequencesState).where(orm.SequencesState.user_id == u.id)).scalar_one_or_none()
        first_dt = seq.first_activity_date if seq else None

        rows = s.execute(
            select(orm.Log)
            .where(orm.Log.user_id == u.id)
            .order_by(orm.Log.day_num.desc(), orm.Log.order_in_day.asc(), orm.Log.id.asc())
        ).scalars().all()

        by_day: dict[str, dict] = {}
        order_keys: list[str] = []
        for r in rows:
            st = str(r.status or "").upper()
            if "DELETED" in st or "PROCESSED" in st:
                continue
            if first_dt and r.day_num > 0:
                iso = (first_dt + timedelta(days=r.day_num - 1)).isoformat()
            elif r.timestamp:
                iso = r.timestamp.date().isoformat()
            else:
                iso = "sem-data"
            if iso not in by_day:
                by_day[iso] = {"date": iso, "gained": 0, "spent": 0, "net": 0, "entries": []}
                order_keys.append(iso)
            tok = int(r.tokens or 0)
            if tok > 0:
                by_day[iso]["gained"] += tok
            elif tok < 0:
                by_day[iso]["spent"] += -tok
            by_day[iso]["net"] += tok
            head = str(r.content or "").split(" : ", 1)[0]
            by_day[iso]["entries"].append({
                "id": r.log_id,
                "time": r.timestamp.strftime("%H:%M") if r.timestamp else "",
                "action": head,
                "tokens": tok,
                "mark": slot_mark(r.agenda_item, bool(r.on_time)),
            })

        # also load imported token_history doc if available
        imp = s.execute(
            select(orm.JournalDoc).where(orm.JournalDoc.user_id == u.id, orm.JournalDoc.doc_key == "token_history")
        ).scalar_one_or_none()
        archive = (imp.payload or {}).get("items", []) if imp else []

        return {
            "balance": int(state.tokens) if state else 0,
            "max_tokens": int(state.max_tokens) if state else 25,
            "days": [by_day[k] for k in order_keys],
            "archive": archive,
        }
    finally:
        s.close()
