CREATE TABLE people (
    id             TEXT PRIMARY KEY,
    name           TEXT NOT NULL,
    nicknames      TEXT NOT NULL DEFAULT '[]',
    relationship   TEXT,
    birthday_month INTEGER,
    birthday_day   INTEGER,
    birthday_year  INTEGER,
    notes          TEXT,
    rev            INTEGER NOT NULL,
    created_at     INTEGER NOT NULL,
    updated_at     INTEGER NOT NULL,
    deleted_at     INTEGER
);
CREATE INDEX idx_people_rev ON people (rev);

CREATE TABLE gift_ideas (
    id         TEXT PRIMARY KEY,
    person_id  TEXT NOT NULL REFERENCES people (id),
    idea       TEXT NOT NULL,
    notes      TEXT,
    bought     INTEGER NOT NULL DEFAULT 0,
    rev        INTEGER NOT NULL,
    created_at INTEGER NOT NULL,
    updated_at INTEGER NOT NULL,
    deleted_at INTEGER
);
CREATE INDEX idx_gift_ideas_rev ON gift_ideas (rev);
CREATE INDEX idx_gift_ideas_person_id ON gift_ideas (person_id);

CREATE TABLE facts (
    id         TEXT PRIMARY KEY,
    key        TEXT NOT NULL,
    value      TEXT NOT NULL,
    person_id  TEXT REFERENCES people (id),
    source     TEXT NOT NULL DEFAULT 'said',
    pinned     INTEGER NOT NULL DEFAULT 0,
    rev        INTEGER NOT NULL,
    created_at INTEGER NOT NULL,
    updated_at INTEGER NOT NULL,
    deleted_at INTEGER
);
CREATE INDEX idx_facts_rev ON facts (rev);
CREATE INDEX idx_facts_person_id ON facts (person_id);
CREATE UNIQUE INDEX idx_facts_live_key ON facts (key) WHERE deleted_at IS NULL;

CREATE TABLE fact_history (
    id          INTEGER PRIMARY KEY AUTOINCREMENT,
    fact_id     TEXT NOT NULL REFERENCES facts (id),
    value       TEXT NOT NULL,
    source      TEXT NOT NULL,
    replaced_at INTEGER NOT NULL
);
CREATE INDEX idx_fact_history_fact_id ON fact_history (fact_id);
