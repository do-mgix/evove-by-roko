"""Storage for inner progression profiles (`user_profiles`) inside a login.

Rule: logs, thoughts, agenda, cycles, media, and journal_docs belong to the
login (`users`). Creating or switching a profile inside a login ONLY swaps
progression state (unlocked actions, attribute ranks, points, tokens,
discoveries, equipment, engine).
"""
from __future__ import annotations

from datetime import datetime

from sqlalchemy import select

from src.infrastructure import orm
from src.infrastructure.db import SessionLocal
from src.infrastructure.repos import _get_user


class ProfileError(ValueError):
    def __init__(self, message: str, status: int = 400):
        super().__init__(message)
        self.status = status


def _now() -> datetime:
    return datetime.now().replace(microsecond=0)


def _iso(d: datetime | None) -> str | None:
    return d.isoformat(timespec="seconds") if d else None


def _user(s, username: str) -> orm.User:
    u = _get_user(s, username)
    if not u:
        raise ProfileError(f"user '{username}' not found", 404)
    return u


def _clean_name(raw) -> str:
    name = " ".join(str(raw or "").split())[:48]
    if not name:
        raise ProfileError("nome do usuário é obrigatório")
    return name


def _view(row: orm.UserProfile) -> dict:
    snap = row.snapshot or {}
    meta = snap.get("m") or {}
    return {
        "id": row.id,
        "name": row.name,
        "active": bool(row.active),
        "actions": len(snap.get("a") or []),
        "attributes": len(snap.get("l") or []),
        "marks": int(meta.get("marks", 0) or 0),
        "points": int(meta.get("build_points", 0) or 0),
        "tokens": int(meta.get("tokens", 0) or 0),
        "created_at": _iso(row.created_at),
        "updated_at": _iso(row.updated_at),
    }


def ensure_active(username: str, live_snapshot: dict) -> list[dict]:
    """Ensure the login has at least one profile ('principal'), update the active
    profile's stored snapshot to `live_snapshot`, and return all profiles."""
    s = SessionLocal()
    try:
        u = _user(s, username)
        rows = s.execute(
            select(orm.UserProfile).where(orm.UserProfile.user_id == u.id).order_by(orm.UserProfile.id.asc())
        ).scalars().all()
        now = _now()
        if not rows:
            first = orm.UserProfile(
                user_id=u.id,
                name="principal",
                active=True,
                snapshot=live_snapshot,
                created_at=now,
                updated_at=now,
            )
            s.add(first)
            s.commit()
            return [_view(first)]
        active = next((r for r in rows if r.active), None)
        if active is None:
            active = rows[0]
            active.active = True
        active.snapshot = live_snapshot
        active.updated_at = now
        s.commit()
        return [_view(r) for r in rows]
    except Exception:
        s.rollback()
        raise
    finally:
        s.close()


def create_profile(username: str, name: str | None, live_snapshot: dict, fresh_snapshot: dict) -> dict:
    """Save the active profile's live snapshot, create a new blank progression
    profile under `username`, mark it active, and return its view."""
    s = SessionLocal()
    try:
        u = _user(s, username)
        rows = s.execute(
            select(orm.UserProfile).where(orm.UserProfile.user_id == u.id).order_by(orm.UserProfile.id.asc())
        ).scalars().all()
        now = _now()
        if not rows:
            first = orm.UserProfile(
                user_id=u.id,
                name="principal",
                active=False,
                snapshot=live_snapshot,
                created_at=now,
                updated_at=now,
            )
            s.add(first)
            s.flush()
            rows = [first]
        else:
            for r in rows:
                if r.active:
                    r.snapshot = live_snapshot
                    r.updated_at = now
                r.active = False

        taken = {r.name.lower() for r in rows}
        if name and str(name).strip():
            clean = _clean_name(name)
            if clean.lower() in taken:
                raise ProfileError(f"já existe um usuário chamado '{clean}' neste login", 409)
        else:
            n = len(rows) + 1
            while f"usuário {n}" in taken:
                n += 1
            clean = f"usuário {n}"

        created = orm.UserProfile(
            user_id=u.id,
            name=clean,
            active=True,
            snapshot=fresh_snapshot,
            created_at=now,
            updated_at=now,
        )
        s.add(created)
        s.commit()
        return _view(created)
    except Exception:
        s.rollback()
        raise
    finally:
        s.close()


def activate_profile(username: str, profile_id: int, live_snapshot: dict) -> tuple[dict, dict]:
    """Save current active profile, mark `profile_id` active, and return (view, target_snapshot)."""
    s = SessionLocal()
    try:
        u = _user(s, username)
        rows = s.execute(
            select(orm.UserProfile).where(orm.UserProfile.user_id == u.id).order_by(orm.UserProfile.id.asc())
        ).scalars().all()
        target = next((r for r in rows if r.id == int(profile_id)), None)
        if not target:
            raise ProfileError(f"profile {profile_id} not found", 404)
        now = _now()
        if target.active:
            target.snapshot = live_snapshot
            target.updated_at = now
            s.commit()
            return _view(target), dict(target.snapshot or {})
        for r in rows:
            if r.active:
                r.snapshot = live_snapshot
                r.updated_at = now
            r.active = (r.id == target.id)
        snap = dict(target.snapshot or {})
        s.commit()
        return _view(target), snap
    except Exception:
        s.rollback()
        raise
    finally:
        s.close()


def reset_profile_snapshot(username: str, profile_id: int, fresh_snapshot: dict) -> tuple[dict, bool]:
    """Reset `profile_id` to `fresh_snapshot`. Returns (view, was_active)."""
    s = SessionLocal()
    try:
        u = _user(s, username)
        row = s.get(orm.UserProfile, int(profile_id))
        if not row or row.user_id != u.id:
            raise ProfileError(f"profile {profile_id} not found", 404)
        row.snapshot = fresh_snapshot
        row.updated_at = _now()
        was_active = bool(row.active)
        s.commit()
        return _view(row), was_active
    except Exception:
        s.rollback()
        raise
    finally:
        s.close()


def delete_profile(username: str, profile_id: int, live_snapshot: dict) -> tuple[bool, dict | None]:
    """Delete a profile slot. Refuses deleting the only profile.
    If the deleted profile was active, activates another and returns (True, new_active_snapshot)."""
    s = SessionLocal()
    try:
        u = _user(s, username)
        rows = s.execute(
            select(orm.UserProfile).where(orm.UserProfile.user_id == u.id).order_by(orm.UserProfile.id.asc())
        ).scalars().all()
        target = next((r for r in rows if r.id == int(profile_id)), None)
        if not target:
            raise ProfileError(f"profile {profile_id} not found", 404)
        if len(rows) <= 1:
            raise ProfileError("o login precisa ter pelo menos um usuário", 409)
        was_active = bool(target.active)
        others = [r for r in rows if r.id != target.id]
        next_snap = None
        if was_active:
            nxt = others[0]
            nxt.active = True
            next_snap = dict(nxt.snapshot or {})
        else:
            for r in others:
                if r.active:
                    r.snapshot = live_snapshot
                    r.updated_at = _now()
        s.delete(target)
        s.commit()
        return was_active, next_snap
    except Exception:
        s.rollback()
        raise
    finally:
        s.close()
