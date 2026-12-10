"""SQLAlchemy ORM models.

One row in `users` per profile. All other tables FK to `users.id` and
include a per-user logical id (`action_id`, `attr_id`, etc) preserved from
the JSON era for compatibility with existing IDs and frontend.

Names map: JSON shape → table. Empty/unused JSON keys (parameters,
statuses, shop_items, tags) are not modeled until needed.
"""
from datetime import datetime, date

from sqlalchemy import (
    BigInteger,
    Boolean,
    Date,
    DateTime,
    Float,
    ForeignKey,
    Index,
    Integer,
    JSON,
    String,
    Text,
    UniqueConstraint,
    text,
)
from sqlalchemy.orm import Mapped, mapped_column, relationship

from src.infrastructure.db import Base

# username - id
class User(Base):
    __tablename__ = "users"

    id: Mapped[int] = mapped_column(BigInteger, primary_key=True, autoincrement=True)
    username: Mapped[str] = mapped_column(String(24), unique=True, nullable=False)
    password_hash: Mapped[str] = mapped_column(String(255), nullable=False)
    # Optional, and only used to recover the password. Stored lower-cased.
    email: Mapped[str | None] = mapped_column(String(254), unique=True, nullable=True)
    # how other profiles and the entities call it (src.domain.names), and what
    # another profile types to add it as an ally
    nickname: Mapped[str | None] = mapped_column(String(24), unique=True, nullable=True)
    passcode: Mapped[str | None] = mapped_column(String(8), unique=True, nullable=True)
    created_at: Mapped[datetime] = mapped_column(DateTime, default=datetime.utcnow, nullable=False)

    state: Mapped["UserState"] = relationship(back_populates="user", uselist=False, cascade="all, delete-orphan")
    tutorial: Mapped[list["UserTutorial"]] = relationship(back_populates="user", cascade="all, delete-orphan")
    sequences_state: Mapped["SequencesState"] = relationship(back_populates="user", uselist=False, cascade="all, delete-orphan")
    actions: Mapped[list["Action"]] = relationship(back_populates="user", cascade="all, delete-orphan")
    attributes: Mapped[list["Attribute"]] = relationship(back_populates="user", cascade="all, delete-orphan")
    skills: Mapped[list["AcquiredSkill"]] = relationship(back_populates="user", cascade="all, delete-orphan")
    agenda_items: Mapped[list["AgendaItem"]] = relationship(back_populates="user", cascade="all, delete-orphan")
    logs: Mapped[list["Log"]] = relationship(back_populates="user", cascade="all, delete-orphan")
    projects: Mapped[list["Project"]] = relationship(back_populates="user", cascade="all, delete-orphan")
    sessions: Mapped[list["Session"]] = relationship(back_populates="user", cascade="all, delete-orphan")


# one row per active login; the token itself is never stored, only its digest
class Session(Base):
    __tablename__ = "sessions"

    token_hash: Mapped[str] = mapped_column(String(64), primary_key=True)
    user_id: Mapped[int] = mapped_column(BigInteger, ForeignKey("users.id", ondelete="CASCADE"), nullable=False, index=True)
    created_at: Mapped[datetime] = mapped_column(DateTime, nullable=False)
    expires_at: Mapped[datetime] = mapped_column(DateTime, nullable=False, index=True)
    last_seen_at: Mapped[datetime] = mapped_column(DateTime, nullable=False)

    user: Mapped["User"] = relationship(back_populates="sessions")

# the highest rank of an attribute whose reward the user already claimed
class RankClaim(Base):
    __tablename__ = "rank_claims"

    user_id: Mapped[int] = mapped_column(BigInteger, ForeignKey("users.id", ondelete="CASCADE"), primary_key=True)
    node_key: Mapped[str] = mapped_column(String(64), primary_key=True)
    claimed_rank: Mapped[int] = mapped_column(Integer, default=0, nullable=False)


# one row per password-reset link sent; like sessions, only the digest is stored
class PasswordReset(Base):
    __tablename__ = "password_resets"

    token_hash: Mapped[str] = mapped_column(String(64), primary_key=True)
    user_id: Mapped[int] = mapped_column(BigInteger, ForeignKey("users.id", ondelete="CASCADE"), nullable=False, index=True)
    created_at: Mapped[datetime] = mapped_column(DateTime, nullable=False)
    expires_at: Mapped[datetime] = mapped_column(DateTime, nullable=False)
    used_at: Mapped[datetime | None] = mapped_column(DateTime, nullable=True)


# user generic info
class UserState(Base):
    __tablename__ = "user_state"

    user_id: Mapped[int] = mapped_column(BigInteger, ForeignKey("users.id", ondelete="CASCADE"), primary_key=True)
    score: Mapped[float] = mapped_column(Float, default=0.0, nullable=False)   # legacy xp, no longer written
    marks: Mapped[int] = mapped_column(Integer, default=0, nullable=False)
    energy: Mapped[int] = mapped_column(Integer, default=25, nullable=False)
    tokens: Mapped[int] = mapped_column(Integer, default=0, nullable=False)
    max_tokens: Mapped[int] = mapped_column(Integer, default=25, nullable=False)
    build_points: Mapped[int] = mapped_column(Integer, default=0, nullable=False)
    skill_points: Mapped[int] = mapped_column(Integer, default=0, nullable=False)
    stage: Mapped[int] = mapped_column(Integer, default=1, nullable=False)
    mode: Mapped[str] = mapped_column(String(32), default="progressive", nullable=False)
    # journey mode (src.domain.journey): when the current stage began, how many
    # of its smaller points were paid, and how many times the energy ran out
    journey_started_at: Mapped[datetime | None] = mapped_column(DateTime, nullable=True)
    journey_points: Mapped[int] = mapped_column(Integer, default=0, nullable=False)
    journey_resets: Mapped[int] = mapped_column(Integer, default=0, nullable=False)
    # when each recovery was last taken (src.domain.recover), and how many in all
    recover_small_at: Mapped[datetime | None] = mapped_column(DateTime, nullable=True)
    recover_large_at: Mapped[datetime | None] = mapped_column(DateTime, nullable=True)
    recover_uses: Mapped[int] = mapped_column(Integer, default=0, nullable=False)
    # the day the shop's discoveries were last counted, and how many it used
    discover_date: Mapped[date | None] = mapped_column(Date, nullable=True)
    discover_used: Mapped[int] = mapped_column(Integer, default=0, nullable=False)
    # when the user last changed their schedule (for agenda-renewal lunar cycles)
    agenda_updated_at: Mapped[datetime | None] = mapped_column(DateTime, nullable=True)
    # when equal to today, today's schedule uses FOLGA slots
    day_off_date: Mapped[date | None] = mapped_column(Date, nullable=True)
    date: Mapped[date] = mapped_column(Date, server_default=text("(CURRENT_DATE)"), nullable=False)
    user: Mapped[User] = relationship(back_populates="state")

# user tutorial check status - priority - status
class UserTutorial(Base):
    __tablename__ = "user_tutorial"

    user_id: Mapped[int] = mapped_column(BigInteger, ForeignKey("users.id", ondelete="CASCADE"), primary_key=True)
    key: Mapped[str] = mapped_column(String(64), primary_key=True)
    status: Mapped[bool] = mapped_column(Boolean, default=False, nullable=False)
    priority: Mapped[int] = mapped_column(Integer, default=0, nullable=False)

    user: Mapped[User] = relationship(back_populates="tutorial")

# user sequences
class SequencesState(Base):
    __tablename__ = "sequences_state"

    user_id: Mapped[int] = mapped_column(BigInteger, ForeignKey("users.id", ondelete="CASCADE"), primary_key=True)
    first_activity_date: Mapped[date | None] = mapped_column(Date, nullable=True)
    last_active_date: Mapped[date | None] = mapped_column(Date, nullable=True)
    consecutive_days: Mapped[int] = mapped_column(Integer, default=0, nullable=False)

    user: Mapped[User] = relationship(back_populates="sequences_state")

# user action relation - diff score token cost : basic info
class Action(Base):
    __tablename__ = "actions"
    __table_args__ = (UniqueConstraint("user_id", "action_id", name="uq_actions_user_action"),)

    id: Mapped[int] = mapped_column(BigInteger, primary_key=True, autoincrement=True)
    user_id: Mapped[int] = mapped_column(BigInteger, ForeignKey("users.id", ondelete="CASCADE"), nullable=False, index=True)
    action_id: Mapped[str] = mapped_column(String(16), nullable=False)
    name: Mapped[str] = mapped_column(String(128), nullable=False)
    type: Mapped[int] = mapped_column(Integer, nullable=False)
    diff: Mapped[int] = mapped_column(Integer, nullable=False)
    value: Mapped[float] = mapped_column(Float, default=0.0, nullable=False)
    max_value: Mapped[float] = mapped_column(Float, default=0.0, nullable=False)
    score: Mapped[float] = mapped_column(Float, default=0.0, nullable=False)
    deleted: Mapped[bool] = mapped_column(Boolean, default=False, nullable=False)
    logic_type: Mapped[str | None] = mapped_column(String(64), nullable=True)
    sub_logic_type: Mapped[str | None] = mapped_column(String(64), nullable=True)
    token_cost: Mapped[int] = mapped_column(Integer, default=0, nullable=False)
    token_gain: Mapped[int] = mapped_column(Integer, default=0, nullable=False)
    # Set on a patch: the action_id of the catalog action it specializes. The patch
    # id is that id plus two digits.
    base_action_id: Mapped[str | None] = mapped_column(String(16), nullable=True)

    user: Mapped[User] = relationship(back_populates="actions")

# user attribute relation 
class Attribute(Base):
    __tablename__ = "attributes"
    __table_args__ = (UniqueConstraint("user_id", "attr_id", name="uq_attributes_user_attr"),)

    id: Mapped[int] = mapped_column(BigInteger, primary_key=True, autoincrement=True)
    user_id: Mapped[int] = mapped_column(BigInteger, ForeignKey("users.id", ondelete="CASCADE"), nullable=False, index=True)
    attr_id: Mapped[str] = mapped_column(String(16), nullable=False)
    name: Mapped[str] = mapped_column(String(128), nullable=False)
    total_score: Mapped[float] = mapped_column(Float, default=0.0, nullable=False)

    user: Mapped[User] = relationship(back_populates="attributes")
    related_actions: Mapped[list["AttributeAction"]] = relationship(cascade="all, delete-orphan")

# unimplemented - attribute action relation 
class AttributeAction(Base):
    """Link table: attribute → action (per-user attribute id refers to per-user action id)."""
    __tablename__ = "attribute_actions"

    attribute_pk: Mapped[int] = mapped_column(BigInteger, ForeignKey("attributes.id", ondelete="CASCADE"), primary_key=True)
    action_id: Mapped[str] = mapped_column(String(16), primary_key=True)

# sub anatomical / conceptual attributes(nodes) decay and level info 
class AttrNode(Base):
    """An attribute. All attributes are the same kind of thing: any of them can
    have weighted children, and one without children is a leaf — the only place
    marks are stored. Seeded from attributes_tree.json.

    `half_life_hours` is kept for a future time-based loss of marks; nothing reads
    it continuously.
    """
    __tablename__ = "attr_nodes"

    id: Mapped[int] = mapped_column(BigInteger, primary_key=True, autoincrement=True)
    key: Mapped[str] = mapped_column(String(64), unique=True, nullable=False)
    name: Mapped[str] = mapped_column(String(128), nullable=False)
    half_life_hours: Mapped[float | None] = mapped_column(Float, nullable=True)
    # Display only: the shop files an action under the practice roots marked here.
    # Scores, degrees and ids never read it.
    shop_group: Mapped[bool] = mapped_column(Boolean, default=False, nullable=False)

# attribute node relation and weight
class AttrEdge(Base):
    """Weighted parent -> child link. A parent's power is the weighted mean of
    its children's.

    A node may have several parents, but at most one primary: the primary chain
    is what defines its degree (depth, root = 1). Non-primary links are how an
    attribute like Força draws on leaves that live elsewhere.
    """
    __tablename__ = "attr_edges"
    __table_args__ = (UniqueConstraint("parent_id", "child_id", name="uq_attr_edge_parent_child"),)

    id: Mapped[int] = mapped_column(BigInteger, primary_key=True, autoincrement=True)
    parent_id: Mapped[int] = mapped_column(BigInteger, ForeignKey("attr_nodes.id", ondelete="CASCADE"), nullable=False, index=True)
    child_id: Mapped[int] = mapped_column(BigInteger, ForeignKey("attr_nodes.id", ondelete="CASCADE"), nullable=False, index=True)
    weight: Mapped[float] = mapped_column(Float, default=0.0, nullable=False)
    is_primary: Mapped[bool] = mapped_column(Boolean, default=True, nullable=False)

# action node(leaf) relation and weight
class ActionContribution(Base):
    """Maps an action (by UPPER-cased name) to a leaf node with weight."""
    __tablename__ = "action_contributions"
    __table_args__ = (UniqueConstraint("action_name", "leaf_id", name="uq_action_contrib_name_leaf"),)

    id: Mapped[int] = mapped_column(BigInteger, primary_key=True, autoincrement=True)
    action_name: Mapped[str] = mapped_column(String(128), nullable=False, index=True)
    leaf_id: Mapped[int] = mapped_column(BigInteger, ForeignKey("attr_nodes.id", ondelete="CASCADE"), nullable=False, index=True)
    weight: Mapped[float] = mapped_column(Float, default=0.0, nullable=False)

# catalog metadata for an action: unit, difficulty and prices
class ActionTemplate(Base):
    """Shop-side metadata for an action name. Copied onto the user's row on buy.

    Separate from `action_contributions` because that table has one row per
    (action, leaf) pair while this metadata is one row per action.
    """
    __tablename__ = "action_templates"

    id: Mapped[int] = mapped_column(BigInteger, primary_key=True, autoincrement=True)
    action_name: Mapped[str] = mapped_column(String(128), unique=True, nullable=False)
    # 5aa-aa-ii: action · parent class · child class · position. Assigned once
    # and stored; it is never derived at runtime, so it never moves.
    code: Mapped[str] = mapped_column(String(7), unique=True, nullable=False)
    # The attribute this action is registered under. Its degree picks the code's
    # classes; like the code, it is recorded, not inferred from weights. NULL for
    # a log action, which is registered under no attribute and takes the reserved
    # class 5-00-00 instead.
    parent_node_id: Mapped[int | None] = mapped_column(BigInteger, ForeignKey("attr_nodes.id"), nullable=True)
    type: Mapped[int] = mapped_column(Integer, default=0, nullable=False)
    diff: Mapped[int] = mapped_column(Integer, default=1, nullable=False)
    cost: Mapped[int] = mapped_column(Integer, default=0, nullable=False)
    token_cost: Mapped[int] = mapped_column(Integer, default=0, nullable=False)
    token_gain: Mapped[int] = mapped_column(Integer, default=0, nullable=False)
    # Six tiers worth 0-5 marks: {"unit", "bounds": [5]} or {"mode": "max", "labels": [6]}.
    # See src.domain.marks.
    tiers: Mapped[dict | None] = mapped_column(JSON, nullable=True)
    # Logged, not trained: leisure. The action feeds no attribute and its marks
    # stay on the action row, out of the profile's total. See src.domain.acting.
    log_only: Mapped[bool] = mapped_column(Boolean, default=False, nullable=False)
    # who made it: "roko" for every action of the system
    author: Mapped[str] = mapped_column(String(32), default="roko", server_default="roko", nullable=False)

# user leaf relation - level and score
class UserLeafScore(Base):
    """A user's marks on a leaf: the rank reached (a permanent checkpoint) and the
    marks above it, with fractions from weighted contributions."""
    __tablename__ = "user_leaf_scores"
    __table_args__ = (UniqueConstraint("user_id", "leaf_id", name="uq_user_leaf"),)

    id: Mapped[int] = mapped_column(BigInteger, primary_key=True, autoincrement=True)
    user_id: Mapped[int] = mapped_column(BigInteger, ForeignKey("users.id", ondelete="CASCADE"), nullable=False, index=True)
    leaf_id: Mapped[int] = mapped_column(BigInteger, ForeignKey("attr_nodes.id", ondelete="CASCADE"), nullable=False, index=True)
    marks: Mapped[float] = mapped_column(Float, default=0.0, nullable=False)
    last_updated_at: Mapped[datetime] = mapped_column(DateTime, default=datetime.utcnow, nullable=False)
    rank_index: Mapped[int] = mapped_column(Integer, default=0, nullable=False)

# registered class numbers for action codes (5 · class1 · class2 · position)
class IdClass1(Base):
    """First class of an action code: one two-digit number per attribute, global."""
    __tablename__ = "id_class1"

    node_id: Mapped[int] = mapped_column(BigInteger, ForeignKey("attr_nodes.id", ondelete="CASCADE"), primary_key=True)
    code: Mapped[str] = mapped_column(String(2), unique=True, nullable=False)


class IdClass2(Base):
    """Second class: a two-digit number for an attribute, scoped to its class1."""
    __tablename__ = "id_class2"
    __table_args__ = (UniqueConstraint("class1_node_id", "code", name="uq_id_class2_code"),)

    class1_node_id: Mapped[int] = mapped_column(BigInteger, ForeignKey("attr_nodes.id", ondelete="CASCADE"), primary_key=True)
    node_id: Mapped[int] = mapped_column(BigInteger, ForeignKey("attr_nodes.id", ondelete="CASCADE"), primary_key=True)
    code: Mapped[str] = mapped_column(String(2), nullable=False)

# user skills relation
class AcquiredSkill(Base):
    __tablename__ = "skills_acquired"

    user_id: Mapped[int] = mapped_column(BigInteger, ForeignKey("users.id", ondelete="CASCADE"), primary_key=True)
    skill_id: Mapped[str] = mapped_column(String(32), primary_key=True)
    acquired_at: Mapped[datetime] = mapped_column(DateTime, default=datetime.utcnow, nullable=False)

    user: Mapped[User] = relationship(back_populates="skills")

# user agenda items
class AgendaItem(Base):
    __tablename__ = "agenda_items"
    __table_args__ = (UniqueConstraint("user_id", "item_id", name="uq_agenda_user_item"),)

    id: Mapped[int] = mapped_column(BigInteger, primary_key=True, autoincrement=True)
    user_id: Mapped[int] = mapped_column(BigInteger, ForeignKey("users.id", ondelete="CASCADE"), nullable=False, index=True)
    item_id: Mapped[str] = mapped_column(String(16), nullable=False)
    day: Mapped[str | None] = mapped_column(String(8), nullable=True)
    date: Mapped[date | None] = mapped_column(Date, nullable=True)
    start_time: Mapped[str | None] = mapped_column(String(8), nullable=True)
    end_time: Mapped[str | None] = mapped_column(String(8), nullable=True)
    label: Mapped[str] = mapped_column(String(128), nullable=False)
    label_kind: Mapped[str] = mapped_column(String(16), default="text", nullable=False)
    label_id: Mapped[str | None] = mapped_column(String(16), nullable=True)

    user: Mapped[User] = relationship(back_populates="agenda_items")

# user logs
class Log(Base):
    __tablename__ = "logs"
    __table_args__ = (UniqueConstraint("user_id", "log_id", name="uq_logs_user_log"),)

    id: Mapped[int] = mapped_column(BigInteger, primary_key=True, autoincrement=True)
    user_id: Mapped[int] = mapped_column(BigInteger, ForeignKey("users.id", ondelete="CASCADE"), nullable=False, index=True)
    log_id: Mapped[int] = mapped_column(BigInteger, nullable=False)
    timestamp: Mapped[datetime] = mapped_column(DateTime, nullable=False, index=True)
    content: Mapped[str] = mapped_column(Text, nullable=False)
    status: Mapped[str] = mapped_column(String(32), default="[CLOUD]", nullable=False)
    xp: Mapped[int] = mapped_column(Integer, default=0, nullable=False)   # legacy, no longer written
    marks: Mapped[int] = mapped_column(Integer, default=0, nullable=False)
    tokens: Mapped[int] = mapped_column(Integer, default=0, nullable=False)
    day_num: Mapped[int] = mapped_column(Integer, default=0, nullable=False, index=True)
    order_in_day: Mapped[int] = mapped_column(Integer, default=0, nullable=False)
    # legacy: the part of the day it was filed under — mo, ev or ni — no longer
    # written; the time and the order in the day say it now
    period: Mapped[str | None] = mapped_column(String(2), nullable=True)
    # the agenda slot this act filled, and whether inside it or its 30 minutes
    # of grace (src.domain.agenda)
    agenda_item: Mapped[str | None] = mapped_column(String(16), nullable=True)
    on_time: Mapped[bool] = mapped_column(Boolean, default=False, nullable=False)
    # what the act changed, as JSON, so deleting the log can take it back:
    # the action, its mark event, the profile's marks, tokens and hp, and the
    # marks each leaf and custom attribute received (main.delete_log)
    undo: Mapped[str | None] = mapped_column(Text, nullable=True)

    user: Mapped[User] = relationship(back_populates="logs")

# user projects: groups of to-dos
class Project(Base):
    __tablename__ = "projects"
    __table_args__ = (UniqueConstraint("user_id", "project_id", name="uq_projects_user_project"),)

    id: Mapped[int] = mapped_column(BigInteger, primary_key=True, autoincrement=True)
    user_id: Mapped[int] = mapped_column(BigInteger, ForeignKey("users.id", ondelete="CASCADE"), nullable=False, index=True)
    project_id: Mapped[str] = mapped_column(String(16), nullable=False)
    name: Mapped[str] = mapped_column(String(255), nullable=False)
    deadline: Mapped[date | None] = mapped_column(Date, nullable=True)
    active: Mapped[bool] = mapped_column(Boolean, default=True, nullable=False)
    created_at: Mapped[datetime] = mapped_column(DateTime, default=datetime.utcnow, nullable=False)
    # time spent active: what earlier stretches added, and when the current began
    active_seconds: Mapped[int] = mapped_column(Integer, default=0, nullable=False)
    active_since: Mapped[datetime | None] = mapped_column(DateTime, nullable=True)
    # "completed" (every to-do done) or "finished" (closed as it stood): an emblem
    outcome: Mapped[str | None] = mapped_column(String(12), nullable=True)
    ended_at: Mapped[datetime | None] = mapped_column(DateTime, nullable=True)

    user: Mapped[User] = relationship(back_populates="projects")
    related_actions: Mapped[list["ProjectAction"]] = relationship(cascade="all, delete-orphan")
    related_attributes: Mapped[list["ProjectAttribute"]] = relationship(cascade="all, delete-orphan")

# action project relation (unimplemented)
class ProjectAction(Base):
    __tablename__ = "project_actions"

    project_pk: Mapped[int] = mapped_column(BigInteger, ForeignKey("projects.id", ondelete="CASCADE"), primary_key=True)
    action_id: Mapped[str] = mapped_column(String(16), primary_key=True)

# attribute project relation (unimplemented)
class ProjectAttribute(Base):
    __tablename__ = "project_attributes"

    project_pk: Mapped[int] = mapped_column(BigInteger, ForeignKey("projects.id", ondelete="CASCADE"), primary_key=True)
    attr_id: Mapped[str] = mapped_column(String(16), primary_key=True)


# attributes a user creates for their patches, outside the default graph
class UserAttribute(Base):
    """Same engine rules as the default graph, with equal weights: a leaf (no
    children) holds the score, a parent is worth the mean of its children."""
    __tablename__ = "user_attributes"
    __table_args__ = (UniqueConstraint("user_id", "name", name="uq_user_attributes_name"),)

    id: Mapped[int] = mapped_column(BigInteger, primary_key=True, autoincrement=True)
    user_id: Mapped[int] = mapped_column(BigInteger, ForeignKey("users.id", ondelete="CASCADE"), nullable=False, index=True)
    parent_id: Mapped[int | None] = mapped_column(BigInteger, ForeignKey("user_attributes.id", ondelete="CASCADE"), nullable=True, index=True)
    name: Mapped[str] = mapped_column(String(64), nullable=False)
    marks: Mapped[float] = mapped_column(Float, default=0.0, nullable=False)
    rank_index: Mapped[int] = mapped_column(Integer, default=0, nullable=False)
    last_updated_at: Mapped[datetime] = mapped_column(DateTime, nullable=False)
    created_at: Mapped[datetime] = mapped_column(DateTime, nullable=False)


# which user attributes a patch trains
class PatchAttribute(Base):
    """Keyed by the patch's action_id text, never by actions.id: save_user
    deletes and reinserts every action row, so that id changes on each save."""
    __tablename__ = "patch_attributes"

    user_id: Mapped[int] = mapped_column(BigInteger, ForeignKey("users.id", ondelete="CASCADE"), primary_key=True)
    patch_action_id: Mapped[str] = mapped_column(String(16), primary_key=True)
    user_attribute_id: Mapped[int] = mapped_column(BigInteger, ForeignKey("user_attributes.id", ondelete="CASCADE"), primary_key=True)
    # the share of the patch's marks this attribute receives, above 0 and at most 1
    weight: Mapped[float] = mapped_column(Float, default=1.0, nullable=False)


# one act as the marks window sees it
class MarkEvent(Base):
    """What each act added to its action's window. `engine_action_id` is the base's
    id for a patch, so a patch and its base share one window."""
    __tablename__ = "mark_events"
    __table_args__ = (Index("ix_mark_events_window", "user_id", "engine_action_id", "acted_at"),)

    id: Mapped[int] = mapped_column(BigInteger, primary_key=True, autoincrement=True)
    user_id: Mapped[int] = mapped_column(BigInteger, ForeignKey("users.id", ondelete="CASCADE"), nullable=False)
    engine_action_id: Mapped[str] = mapped_column(String(16), nullable=False)
    action_id: Mapped[str] = mapped_column(String(16), nullable=False)
    acted_at: Mapped[datetime] = mapped_column(DateTime, nullable=False)
    option_index: Mapped[int] = mapped_column(Integer, nullable=False)
    amount: Mapped[float] = mapped_column(Float, nullable=False)
    marks: Mapped[int] = mapped_column(Integer, nullable=False)


# one fight against a journey boss (src.domain.battle)
class Battle(Base):
    """`run` is how many times the journey restarted when it was fought: the
    bosses of a new run are new, so a boss is beaten once per run."""
    __tablename__ = "battles"
    __table_args__ = (Index("ix_battles_user_run", "user_id", "run", "stage", "slot"),)

    id: Mapped[int] = mapped_column(BigInteger, primary_key=True, autoincrement=True)
    user_id: Mapped[int] = mapped_column(BigInteger, ForeignKey("users.id", ondelete="CASCADE"), nullable=False)
    run: Mapped[int] = mapped_column(Integer, nullable=False)
    stage: Mapped[int] = mapped_column(Integer, nullable=False)
    slot: Mapped[int] = mapped_column(Integer, nullable=False)
    boss_name: Mapped[str] = mapped_column(String(32), nullable=False)
    won: Mapped[bool] = mapped_column(Boolean, nullable=False)
    dealt: Mapped[int] = mapped_column(Integer, default=0, nullable=False)
    taken: Mapped[int] = mapped_column(Integer, default=0, nullable=False)
    best_hit: Mapped[int] = mapped_column(Integer, default=0, nullable=False)
    points: Mapped[int] = mapped_column(Integer, default=0, nullable=False)
    fought_at: Mapped[datetime] = mapped_column(DateTime, nullable=False)


# an item of journey equipment the user bought (src.domain.equipment)
class UserEquipment(Base):
    __tablename__ = "user_equipment"

    user_id: Mapped[int] = mapped_column(BigInteger, ForeignKey("users.id", ondelete="CASCADE"), primary_key=True)
    item_id: Mapped[str] = mapped_column(String(32), primary_key=True)
    equipped: Mapped[bool] = mapped_column(Boolean, default=False, nullable=False)
    bought_at: Mapped[datetime] = mapped_column(DateTime, nullable=False)


# a list of actions to do, closed by hand (src.domain.economy.todo_reward)
class Todo(Base):
    __tablename__ = "todos"

    id: Mapped[int] = mapped_column(BigInteger, primary_key=True, autoincrement=True)
    user_id: Mapped[int] = mapped_column(BigInteger, ForeignKey("users.id", ondelete="CASCADE"), nullable=False, index=True)
    title: Mapped[str] = mapped_column(String(128), nullable=False)
    project_pk: Mapped[int | None] = mapped_column(BigInteger, ForeignKey("projects.id", ondelete="SET NULL"), nullable=True)
    deadline: Mapped[date | None] = mapped_column(Date, nullable=True)
    created_at: Mapped[datetime] = mapped_column(DateTime, nullable=False)
    done_at: Mapped[datetime | None] = mapped_column(DateTime, nullable=True)
    # the points its completion paid
    reward: Mapped[int] = mapped_column(Integer, default=0, nullable=False)


class TodoAction(Base):
    __tablename__ = "todo_actions"

    todo_id: Mapped[int] = mapped_column(BigInteger, ForeignKey("todos.id", ondelete="CASCADE"), primary_key=True)
    action_id: Mapped[str] = mapped_column(String(16), primary_key=True)


# a few words on a log, or on the whole day when log_id is empty
class Thought(Base):
    __tablename__ = "thoughts"
    __table_args__ = (Index("ix_thoughts_user_day", "user_id", "day"),)

    id: Mapped[int] = mapped_column(BigInteger, primary_key=True, autoincrement=True)
    user_id: Mapped[int] = mapped_column(BigInteger, ForeignKey("users.id", ondelete="CASCADE"), nullable=False)
    day: Mapped[date] = mapped_column(Date, nullable=False)
    log_id: Mapped[int | None] = mapped_column(BigInteger, nullable=True)
    content: Mapped[str] = mapped_column(Text, nullable=False)
    # the title the thought is about, a tag (src.domain.media)
    media_id: Mapped[int | None] = mapped_column(BigInteger, ForeignKey("media.id", ondelete="SET NULL"), nullable=True)
    created_at: Mapped[datetime] = mapped_column(DateTime, nullable=False)
    updated_at: Mapped[datetime] = mapped_column(DateTime, nullable=False)


# a title a profile watches, reads or plays: the tag on a thought
class Media(Base):
    __tablename__ = "media"
    __table_args__ = (UniqueConstraint("user_id", "kind", "title", name="uq_media_user_kind_title"),)

    id: Mapped[int] = mapped_column(BigInteger, primary_key=True, autoincrement=True)
    user_id: Mapped[int] = mapped_column(BigInteger, ForeignKey("users.id", ondelete="CASCADE"), nullable=False)
    kind: Mapped[str] = mapped_column(String(16), nullable=False)
    title: Mapped[str] = mapped_column(String(160), nullable=False)
    status: Mapped[str] = mapped_column(String(16), nullable=False, default="fila")
    # where it is played or read, as the journal groups its games: "3DS", "PC"
    note: Mapped[str | None] = mapped_column(String(64), nullable=True)
    # the patch it became, once it kept coming back
    patch_action_id: Mapped[str | None] = mapped_column(String(16), nullable=True)
    created_at: Mapped[datetime] = mapped_column(DateTime, nullable=False)
    finished_at: Mapped[datetime | None] = mapped_column(DateTime, nullable=True)


# a catalog action the user discovered: only these show in the shop
class UserDiscovery(Base):
    __tablename__ = "user_discoveries"

    user_id: Mapped[int] = mapped_column(BigInteger, ForeignKey("users.id", ondelete="CASCADE"), primary_key=True)
    action_name: Mapped[str] = mapped_column(String(128), primary_key=True)
    discovered_at: Mapped[datetime] = mapped_column(DateTime, nullable=False)


# another profile added by its passcode
class Ally(Base):
    __tablename__ = "allies"

    user_id: Mapped[int] = mapped_column(BigInteger, ForeignKey("users.id", ondelete="CASCADE"), primary_key=True)
    ally_id: Mapped[int] = mapped_column(BigInteger, ForeignKey("users.id", ondelete="CASCADE"), primary_key=True)
    created_at: Mapped[datetime] = mapped_column(DateTime, nullable=False)


# a profile's evove: its modules, story, counters and selector, as JSON
# (src.domain.engine), and the passcode that hands the build to someone else
class UserEngine(Base):
    __tablename__ = "user_engine"

    user_id: Mapped[int] = mapped_column(BigInteger, ForeignKey("users.id", ondelete="CASCADE"), primary_key=True)
    passcode: Mapped[str] = mapped_column(String(8), nullable=False, unique=True)
    state: Mapped[str] = mapped_column(Text, nullable=False)
    updated_at: Mapped[datetime] = mapped_column(DateTime, nullable=False)


# a recurring lunar cycle (~/journal/lua): e.g. NOVA AGENDA every 2 moons
class AgendaCycle(Base):
    __tablename__ = "agenda_cycles"

    id: Mapped[int] = mapped_column(BigInteger, primary_key=True, autoincrement=True)
    user_id: Mapped[int] = mapped_column(BigInteger, ForeignKey("users.id", ondelete="CASCADE"), nullable=False, index=True)
    title: Mapped[str] = mapped_column(String(128), nullable=False)
    moons: Mapped[int] = mapped_column(Integer, default=1, nullable=False)
    # "agenda" (requires modifying agenda_items in evove before completion), "entertainment", or "custom"
    kind: Mapped[str] = mapped_column(String(24), default="custom", nullable=False)
    due_date: Mapped[date] = mapped_column(Date, nullable=False)
    opened_at: Mapped[datetime] = mapped_column(DateTime, nullable=False)
    last_done_at: Mapped[datetime | None] = mapped_column(DateTime, nullable=True)
    completions: Mapped[int] = mapped_column(Integer, default=0, nullable=False)
    note: Mapped[str | None] = mapped_column(String(255), nullable=True)
    created_at: Mapped[datetime] = mapped_column(DateTime, nullable=False)


# a structured JSON document imported from ~/journal (or edited in evove), tied to a user
class JournalDoc(Base):
    __tablename__ = "journal_docs"
    __table_args__ = (UniqueConstraint("user_id", "doc_key", name="uq_journal_docs_user_key"),)

    id: Mapped[int] = mapped_column(BigInteger, primary_key=True, autoincrement=True)
    user_id: Mapped[int] = mapped_column(BigInteger, ForeignKey("users.id", ondelete="CASCADE"), nullable=False, index=True)
    doc_key: Mapped[str] = mapped_column(String(64), nullable=False)
    title: Mapped[str] = mapped_column(String(128), nullable=False)
    category: Mapped[str] = mapped_column(String(32), default="registros", nullable=False)
    payload: Mapped[dict] = mapped_column(JSON, nullable=False)
    item_count: Mapped[int] = mapped_column(Integer, default=0, nullable=False)
    updated_at: Mapped[datetime] = mapped_column(DateTime, nullable=False)


# a progression profile ("usuário") inside a login: holds unlocked actions,
# attribute ranks, points, tokens, discoveries, equipment and engine state.
# Logs, thoughts, agenda and journal_docs belong to the login (`users`) and
# are shared across all profiles of that login.
class UserProfile(Base):
    __tablename__ = "user_profiles"
    __table_args__ = (UniqueConstraint("user_id", "name", name="uq_user_profiles_user_name"),)

    id: Mapped[int] = mapped_column(BigInteger, primary_key=True, autoincrement=True)
    user_id: Mapped[int] = mapped_column(BigInteger, ForeignKey("users.id", ondelete="CASCADE"), nullable=False, index=True)
    name: Mapped[str] = mapped_column(String(48), nullable=False)
    active: Mapped[bool] = mapped_column(Boolean, default=False, nullable=False)
    snapshot: Mapped[dict] = mapped_column(JSON, nullable=False)
    created_at: Mapped[datetime] = mapped_column(DateTime, nullable=False)
    updated_at: Mapped[datetime] = mapped_column(DateTime, nullable=False)
