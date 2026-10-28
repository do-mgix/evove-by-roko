"""agenda slots: the log that filled one, and whether on time

Revision ID: f2a4c6e8b0d3
Revises: e1f3a5b7c9d2
Create Date: 2026-10-28 14:00:00.000000

The day's agenda is a schedule of slots, as ~/journal/agenda writes them
("1100-1720 : TRABALHO"). The first act of a slot's action that day fills it:
`logs.agenda_item` names the item, `logs.on_time` says the act came inside the
slot or within 30 minutes of its end (src.domain.agenda).

The part of the day a log was filed under (`logs.period`: mo, ev, ni) is no
longer written — the log's time and its place in the day say it — and stays
for the logs that have one.
"""
from typing import Sequence, Union

from alembic import op
import sqlalchemy as sa


revision: str = "f2a4c6e8b0d3"
down_revision: Union[str, None] = "e1f3a5b7c9d2"
branch_labels: Union[str, Sequence[str], None] = None
depends_on: Union[str, Sequence[str], None] = None


def upgrade() -> None:
    op.add_column("logs", sa.Column("agenda_item", sa.String(16), nullable=True))
    op.add_column("logs", sa.Column("on_time", sa.Boolean(), nullable=False, server_default=sa.false()))


def downgrade() -> None:
    op.drop_column("logs", "on_time")
    op.drop_column("logs", "agenda_item")
