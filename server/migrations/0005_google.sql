CREATE TABLE google_account (
    id            INTEGER PRIMARY KEY CHECK (id = 1),
    email         TEXT NOT NULL,
    refresh_token TEXT NOT NULL,
    updated_at    INTEGER NOT NULL
);
