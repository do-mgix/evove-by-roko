"""user_profiles: progression slots inside a login (logs/journal stay per login)

Revision ID: b4d6f8a0c2e5
Revises: a9c3e5f7b1d4
Create Date: 2026-12-10 11:45:00.000000

Enforces "registro por login": a login (`users`) owns one shared set of logs,
thoughts, agenda, lunar cycles, media, and journal_docs. Inside a login, the
user can create and switch between multiple progression profiles (`user_profiles`),
changing only unlocked actions, attribute ranks, points, tokens, discoveries,
equipment, and the engine state — never wiping or branching the login's logs.
"""
from typing import Sequence, Union

from alembic import op
import sqlalchemy as sa


revision: str = "b4d6f8a0c2e5"
down_revision: Union[str, None] = "a9c3e5f7b1d4"
branch_labels: Union[str, Sequence[str], None] = None
depends_on: Union[str, Sequence[str], None] = None


def upgrade() -> None:
    op.create_table(
        "user_profiles",
        sa.Column("id", sa.BigInteger(), primary_key=True, autoincrement=True),
        sa.Column("user_id", sa.BigInteger(), sa.ForeignKey("users.id", ondelete="CASCADE"), nullable=False, index=True),
        sa.Column("name", sa.String(48), nullable=False),
        sa.Column("active", sa.Boolean(), nullable=False, server_default=sa.false()),
        sa.Column("snapshot", sa.JSON(), nullable=False),
        sa.Column("created_at", sa.DateTime(), nullable=False),
        sa.Column("updated_at", sa.DateTime(), nullable=False),
        sa.UniqueConstraint("user_id", "name", name="uq_user_profiles_user_name"),
    )


def downgrade() -> None:
    op.drop_table("user_profiles")
