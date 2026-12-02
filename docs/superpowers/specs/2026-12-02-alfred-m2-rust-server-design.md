# Alfred V2 — Milestone 2 (Rust server and to-dos) design

Date: 2026-12-02
Linear: project P-DEV-9, milestone "M2: Rust MCP server and to-dos", tickets DEV-113, DEV-114, DEV-115, DEV-116.

## Intent

Alfred needs somewhere to keep Dan's own data, starting with to-dos and named lists (shopping and so on), so that "Add milk to the shopping list" and "What's on my to-do list?" work by voice. The Alfred app also becomes a place to look at those lists, tick things off and add items by hand. M2 builds the server that owns that data, connects Alfred to it, and adds a lists screen to the app.

## Decisions Dan made

- **The server is written in Rust**, not Laravel.
- **It runs on this Mac for now** and moves to a Linux machine later.
- **Only Alfred uses the server in M2.** The Claude app (claude.ai custom connector) is a later ticket, so M2 needs no public URL and no OAuth.
- **Approach: MCP for Alfred, plus a small REST API for the app's lists screen**, both in one server sharing one store and one token.

## Goals

1. A Rust server in `server/` that exposes MCP tools over streamable HTTP (DEV-113), protected by a bearer token, with a `ping` test tool.
2. To-do and list tools on that server (DEV-115).
3. Alfred uses the server's tools alongside its own phone tools, through the existing `ToolSource` interface (DEV-114).
4. A lists screen in the app, backed by a Room cache, with offline edits synced to the server (DEV-116).
5. Reachable from the phone anywhere, over HTTPS, without being public.

## Non-goals

- Claude app / OAuth / public URL (later ticket).
- People, memory, reminders (M3, M4).
- Multiple users or accounts.
- Hosting on Linux or AWS. M2 only keeps the server easy to move.
- Real-time push from server to phone.

## Anti-goals

- The server reachable from the public internet.
- Losing a to-do in sync. Edits made offline must eventually reach the server.
- The server being down breaking alarms, calendar or time on the phone.
- Tool replies that are too long to speak.

## Approaches considered

| Approach | Trade-off | Outcome |
|---|---|---|
| **MCP for Alfred + small REST API for the lists screen** | Two routes into the same data, but each fits its job: MCP replies are short spoken text for Claude, and REST gives structured data and "changes since" for offline sync. | **Chosen by Dan.** |
| MCP only | Less server code, but tools would have to return spoken text and structured data, and MCP has no "changes since" for syncing. | Not chosen. |
| Separate services | Overkill for one user. | Dropped. |

## Server (`server/`)

### Stack (my calls)
- Rust stable, installed with `rustup` (Dan approves the install). One crate, `alfred-server`, building one binary that runs the same on macOS and Linux.
- `tokio`, `axum` (HTTP), `rmcp` with its server and streamable-HTTP transport features (MCP), `sqlx` with SQLite and embedded migrations (runtime-checked queries, so building needs no database), `serde`, `tracing`, `dotenvy`, `uuid` (v7) and `time`.
- Config is in `.env` (git-ignored), with `.env.example` committed:
  - `ALFRED_BIND=127.0.0.1:8787`: listens on loopback only. Tailscale provides the HTTPS front door.
  - `ALFRED_TOKEN=<long random secret>`
  - `ALFRED_DATABASE=data/alfred.db`. The `data/` folder is git-ignored and created if missing.
- Moving to Linux later means copying the binary, the `.env` file and the database file. A systemd unit or Dockerfile can be added then. M2 doesn't need one.

### Network
- Tailscale runs on the Mac and on Dan's phone. `tailscale serve --bg 8787` publishes the server at `https://<mac-name>.<tailnet>.ts.net` to Dan's tailnet only, with a valid HTTPS certificate.
- While the Mac sleeps or is away, the server is unreachable. That's expected. See "Server down" below.
- Setup steps go in `server/README.md`. Installing Tailscale is Dan's step, done on his devices.

### Authentication
- Every route except `GET /health` needs `Authorization: Bearer <ALFRED_TOKEN>`, compared in constant time.
- Missing or wrong token returns 401 with no body detail. The token is never logged.
- `server/README.md` documents generating the token (e.g. `openssl rand -hex 32`).

### Data model (SQLite)
- `lists`: `id` (UUIDv7 text), `name`, `rev`, `created_at`, `updated_at`, `deleted_at` (nullable).
- `items`: `id` (UUIDv7 text), `list_id`, `text`, `done` (bool), `due_date` (nullable ISO date), `notes` (nullable), `position` (real), `rev`, `created_at`, `updated_at`, `deleted_at` (nullable).
- IDs are UUIDs so the phone can create rows offline. Deletes are tombstones (`deleted_at`), so the phone can learn about them in a sync.
- **`rev`** is a server-wide counter. Every write, whether from MCP, REST or a cascade, takes the next value, inside the same transaction. Sync uses `rev`, not clocks (my call), so phone clock skew can't cause a wrong overwrite and no change is missed between reads.
- Timestamps are UTC milliseconds since the epoch, set by the server. They are for display only and never compared across devices.
- **List names** are unique among lists that aren't deleted, compared by the normalised name (see matching). Creating a list whose name matches a deleted one creates a new list. The app doesn't create lists in M2; only voice or MCP can.
- **Deleting a list** tombstones its items too, each with its own `rev`.
- **`position`**: new items go at the end (max + 1). M2 has no reordering anywhere.

### MCP endpoint (`/mcp`)
- Streamable HTTP via `rmcp`. Server name `alfred`.
- Tool code is grouped by domain (`tools/system.rs`, `tools/lists.rs`), so people, memory and reminders slot in later.
- Schemas must suit Alfred's strict-mode Claude calls: no `minimum`, `maximum`, `minLength` or `maxLength`. Optional fields stay out of `required`.
- Replies are short, plain sentences or short line lists, written to be spoken.

Tools:
- `ping` → "pong".
- `list_lists` → each list's name with its count of items not done, e.g. "Shopping (3), To-do (5)".
- `create_list {name}` → creates it, or says it already exists (case-insensitive match).
- `add_item {list, text, due_date?, notes?}` → adds the item to the matched list. If no list matches, returns an error naming the lists that do exist, so Claude can ask Dan or call `create_list`.
- `list_items {list, include_done?}` → the list's items, not-done ones by default, numbered, with due dates.
- `complete_item {list, item}` and `remove_item {list, item}`.
  - `item` is matched by fuzzy text, or by the number shown by `list_items`.
  - Numbers follow `position` order among not-done items, which is stable within a conversation because nothing reorders. IDs are not exposed to Claude.
  - If the match is ambiguous, the reply is an error listing the candidates.

### List-name matching
Dan says "shopping", the list is called "Shopping list".
- Normalise both names: lowercase, trim, strip a trailing "list", collapse spaces, drop punctuation.
- Match in order: exact normalised match, then one name containing the other, then Levenshtein distance ≤ 2.
- More than one match at the same step is an error listing the candidates.

Item matching uses the same steps within the list.

### REST API (`/api`, for the app's lists screen)
- `GET /api/sync?since=<rev>`
  - Returns `{ rev, lists: [...], items: [...] }`: every list and item with `rev > since`, tombstones included. `rev` is the highest `rev` included, or `since` if nothing changed.
  - `since=0` returns everything.
- `POST /api/sync` with `{ since, items: [...] }` containing the phone's changed items.
  - The app only edits items in M2 (add, tick or untick, delete), so it pushes items only.
  - Each pushed item is a full row.
  - The server applies it in arrival order and gives it a new `rev` (my call: last write to *arrive* wins; fine for one user).
  - Exceptions:
    - A push for an item that is tombstoned on the server is ignored, because a delete wins.
    - A push for an item whose list is tombstoned is also ignored.
    - A pushed delete is a row with `deleted_at` set.
  - New items from the phone keep their phone-made UUID. A replayed push is idempotent: same id, same content.
  - Returns the same shape as `GET` from the given `since`, so the phone catches up in one round trip.
- The JSON uses snake_case field names. Timestamps are integer milliseconds.

## Android (`android/`)

### MCP client tool source (DEV-114)
- `McpToolSource : ToolSource`, using the official MCP Kotlin SDK (`io.modelcontextprotocol:kotlin-sdk`) streamable-HTTP client.
  - The connection carries the bearer token.
  - If the SDK proves unsuitable on Android, the fallback is a minimal JSON-RPC client over OkHttp for `initialize`, `tools/list` and `tools/call`. The builder records the choice.
- Settings gains "Alfred server URL" and "Alfred server token". The token is encrypted with the same Keystore cipher as the API key.
- The tool list is fetched when the overlay opens, **at the same time as listening starts**. The first tool-loop run waits for it for at most 4 seconds from overlay open, so normally there is no extra delay. The result is cached for that conversation.
- Each remote tool call has a 10-second timeout and no retry.
- Tailscale's `*.ts.net` certificates are publicly trusted (Let's Encrypt), so no custom network-security config is needed.
- The phone's Tailscale app must be connected. The app can't tell "Tailscale off" from "Mac asleep", so the unavailable message says: "the Alfred server can't be reached; check Tailscale is on and the Mac is awake".
- **Server down:**
  - Remote tools are left out for that conversation.
  - The system prompt's dynamic part adds "Your list tools are unavailable right now (the Alfred server can't be reached)", so Claude can say so.
  - Alarms, calendar and time are unaffected.
  - A remote call that fails mid-conversation becomes an `isError` tool result, the same as local tool errors.
- **Name clashes:** local tools keep their name, and a clashing remote tool is renamed `server_<name>`.
- MCP results map to Alfred's `ToolResult`: text content parts, plus `isError`.

### Lists screen and Room cache (DEV-116)
- Room database `alfred.db` with `ListEntity` and `ItemEntity`, mirroring the server columns, plus `dirty: Boolean` for rows changed locally and not yet pushed.
- `ListsRepository`: Room is the source of truth for the screen, and the server is the source of truth for data.
- `sync()` runs these steps:
  1. Push dirty rows.
  2. Take the server's response.
  3. Upsert it into Room, using the same newest-`updated_at`-wins rule.
  4. Clear the `dirty` flags.
  5. Store the returned `rev` as the next `since`.

  One sync runs at a time.
- **When sync runs:**
  - When the app opens.
  - After every local edit.
  - After an overlay conversation that called a remote list tool.
  - When the network comes back, through a WorkManager one-off job with a connectivity constraint, so offline edits get pushed.
  - The job reads the URL and token from the same settings store. It isn't scheduled when no server is configured.
  - The phone stores the last `rev` it received as its next `since`.
- **Screens:**
  - **Home** becomes the lists overview: each list with its count of items not done.
  - The setup checklist stays at the top until every step is done, then folds to a "Setup" link.
  - **List detail:** items, a tick box to mark one done, swipe to delete, and an add-item field. Edits write to Room immediately, marked dirty, then sync.
  - **Offline:** cached lists show as normal, with a small "Offline" note when the last sync failed.
- If no server is configured, the lists overview explains how to set one up in Settings.

## Testing
- **Server:**
  - Unit tests for name matching and for last-write-wins merging.
  - Integration tests against an in-memory SQLite, driving the axum router directly:
    - auth: 401 without the token, and on `/health` no token needed
    - REST sync round trips, tombstones included
    - each MCP tool through `rmcp`'s in-process client, or JSON-RPC requests to `/mcp`
  - `cargo test`, `cargo clippy -- -D warnings` and `cargo fmt --check` all pass.
- **Android:**
  - JVM tests for `McpToolSource`, using a fake MCP transport or a fake JSON-RPC server via OkHttp `MockWebServer`:
    - lists tools
    - maps results
    - renames clashing tools
    - an unreachable server gives no tools and no crash
  - JVM tests for the system-prompt "unavailable" line.
  - JVM tests for `ListsRepository` sync merging, using an in-memory fake of Room or Robolectric's Room, and a fake API.
- **On the phone:**
  - "Add milk to the shopping list" then "What's on my shopping list?" by voice.
  - The item appears in the app.
  - Ticking it in the app shows as done when asked by voice.
  - With the Mac asleep, Alfred still sets alarms and says the list tools are unavailable.

## Order of work
DEV-113, then DEV-115, then DEV-114, then DEV-116. Each ends with something testable on its own.

## Left to the builder
- Exact crate versions (latest stable at build time).
- The exact `rmcp` and Kotlin SDK APIs, checked against their docs.
- Compose layout details, within plain Material 3.
- Room vs. Robolectric approach for repository tests.
