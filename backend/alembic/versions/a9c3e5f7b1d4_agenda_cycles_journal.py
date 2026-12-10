"""agenda cycles (lua), journal json archive, day-off mode, and terapia action

Revision ID: a9c3e5f7b1d4
Revises: f2a4c6e8b0d3
Create Date: 2026-12-10 11:00:00.000000

Brings the rest of ~/journal into the database, tied to each user account:
- `agenda_cycles` (~/journal/lua): lunar cycles such as "NOVA AGENDA" (every
  N moons) that advance on completion. A cycle with kind='agenda' requires
  an actual change to the user's agenda (`user_state.agenda_updated_at` after
  the cycle opened) before it can be marked done;
- `journal_docs`: structured JSON documents converted from ~/journal (active
  data, journal entries, token history, dieta, treino, banho, conselho, sonho,
  metas, norma, etc.) attached to the user's account;
- `user_state.agenda_updated_at` and `user_state.day_off_date` (for FOLGA
  schedules);
- `TERAPIA` (5000022), a neutral log action present in ~/journal.
"""
import json
from typing import Sequence, Union

from alembic import op
import sqlalchemy as sa


revision: str = "a9c3e5f7b1d4"
down_revision: Union[str, None] = "f2a4c6e8b0d3"
branch_labels: Union[str, Sequence[str], None] = None
depends_on: Union[str, Sequence[str], None] = None


TERAPIA = (
    "TERAPIA",
    "5000022",
    {"unit": "min", "bounds": [15, 30, 45, 60, 90]},
)


def upgrade() -> None:
    op.create_table(
        "agenda_cycles",
        sa.Column("id", sa.BigInteger(), primary_key=True, autoincrement=True),
        sa.Column("user_id", sa.BigInteger(), sa.ForeignKey("users.id", ondelete="CASCADE"), nullable=False, index=True),
        sa.Column("title", sa.String(128), nullable=False),
        sa.Column("moons", sa.Integer(), nullable=False, server_default="1"),
        sa.Column("kind", sa.String(24), nullable=False, server_default="custom"),
        sa.Column("due_date", sa.Date(), nullable=False),
        sa.Column("opened_at", sa.DateTime(), nullable=False),
        sa.Column("last_done_at", sa.DateTime(), nullable=True),
        sa.Column("completions", sa.Integer(), nullable=False, server_default="0"),
        sa.Column("note", sa.String(255), nullable=True),
        sa.Column("created_at", sa.DateTime(), nullable=False),
    )

    op.create_table(
        "journal_docs",
        sa.Column("id", sa.BigInteger(), primary_key=True, autoincrement=True),
        sa.Column("user_id", sa.BigInteger(), sa.ForeignKey("users.id", ondelete="CASCADE"), nullable=False, index=True),
        sa.Column("doc_key", sa.String(64), nullable=False),
        sa.Column("title", sa.String(128), nullable=False),
        sa.Column("category", sa.String(32), nullable=False, server_default="registros"),
        sa.Column("payload", sa.JSON(), nullable=False),
        sa.Column("item_count", sa.Integer(), nullable=False, server_default="0"),
        sa.Column("updated_at", sa.DateTime(), nullable=False),
        sa.UniqueConstraint("user_id", "doc_key", name="uq_journal_docs_user_key"),
    )

    op.add_column("user_state", sa.Column("agenda_updated_at", sa.DateTime(), nullable=True))
    op.add_column("user_state", sa.Column("day_off_date", sa.Date(), nullable=True))

    conn = op.get_bind()
    name, code, tiers = TERAPIA
    exists = conn.execute(
        sa.text("SELECT 1 FROM action_templates WHERE action_name = :n"), {"n": name}
    ).fetchone()
    if not exists:
        conn.execute(
            sa.text("""INSERT INTO action_templates
                (action_name, code, parent_node_id, type, diff, cost, token_cost, token_gain, tiers, log_only)
                VALUES (:n, :c, NULL, 0, 0, 0, 0, 0, :t, 1)"""),
            {"n": name, "c": code, "t": json.dumps(tiers, ensure_ascii=False)},
        )


def downgrade() -> None:
    conn = op.get_bind()
    name, code, _tiers = TERAPIA
    conn.execute(sa.text("DELETE FROM mark_events WHERE action_id LIKE :p OR engine_action_id = :c"),
                 {"p": code + "%", "c": code})
    conn.execute(sa.text("DELETE FROM actions WHERE action_id LIKE :p"), {"p": code + "%"})
    conn.execute(sa.text("DELETE FROM user_discoveries WHERE action_name = :n"), {"n": name})
    conn.execute(sa.text("DELETE FROM action_templates WHERE code = :c"), {"c": code})

    op.drop_column("user_state", "day_off_date")
    op.drop_column("user_state", "agenda_updated_at")
    op.drop_table("journal_docs")
    op.drop_table("agenda_cycles")
