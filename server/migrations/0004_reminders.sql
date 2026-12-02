CREATE TABLE reminders (
    id            TEXT PRIMARY KEY,
    text          TEXT NOT NULL,
    anchor_local  TEXT NOT NULL,
    due_local     TEXT NOT NULL,
    due_at        INTEGER NOT NULL,
    repeat        TEXT NOT NULL DEFAULT 'none',
    person_id     TEXT REFERENCES people (id),
    snoozed_until INTEGER,
    done_at       INTEGER,
    rev           INTEGER NOT NULL,
    created_at    INTEGER NOT NULL,
    updated_at    INTEGER NOT NULL,
    deleted_at    INTEGER
);
CREATE INDEX idx_reminders_rev ON reminders (rev);
