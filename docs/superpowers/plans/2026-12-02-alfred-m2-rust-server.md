# Alfred V2 M2 (Rust server and to-dos) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A private Rust server holding Dan's to-dos and lists. Alfred uses it through MCP and the app shows and edits the lists, with offline sync.

**Architecture:**
- `server/` is one axum binary. It serves `/mcp` (rmcp streamable HTTP) and `/api/sync` (REST) over one SQLite store, where every write takes the next value of a global `rev`.
- It sits behind a bearer token on 127.0.0.1. Tailscale `serve` provides HTTPS to Dan's devices.
- The Android app gains an `McpToolSource` in its existing tool registry, plus a Room cache and a lists screen that syncs by `rev`.

**Tech Stack:**
- Server: Rust stable, tokio, axum, rmcp (server + streamable-http), sqlx (sqlite, migrations), serde, tracing, dotenvy, uuid v7, strsim.
- Android: OkHttp, kotlinx.serialization, Room, WorkManager, MockWebServer (tests).

**Spec:** `docs/superpowers/specs/2026-12-02-alfred-m2-rust-server-design.md`

## Global Constraints

- Server crate `alfred-server` in `server/`. It builds and passes `cargo test`, `cargo clippy --all-targets -- -D warnings` and `cargo fmt --check` on macOS and Linux.
- Config comes from `.env` (git-ignored); `server/.env.example` is committed. Values: `ALFRED_BIND=127.0.0.1:8787`, `ALFRED_TOKEN`, `ALFRED_DATABASE=data/alfred.db`. `server/data/` is git-ignored.
- Every route except `GET /health` needs `Authorization: Bearer <ALFRED_TOKEN>`, compared in constant time. A failure returns 401 with an empty body. The token is never logged.
- IDs are UUIDv7 text. Deletes are tombstones (`deleted_at`). Every write, cascades included, takes the next global `rev` in the same transaction. Timestamps are UTC epoch milliseconds, set by the server, for display only.
- List names are unique among live lists by normalised name. New items go at position max+1. There is no reordering.
- MCP tool schemas must not use `minimum`/`maximum`/`multipleOf`/`minLength`/`maxLength`, and optional fields stay out of `required`. Replies are short spoken sentences.
- Sync rule: a pushed item is applied in arrival order and gets a new `rev`. A push for a tombstoned item, or for an item whose list is tombstoned, is ignored. A replayed identical push is idempotent.
- The app edits items only (add, tick/untick, delete). It never creates lists in M2.
- Android remote timeouts: tool-list fetch starts at overlay open and the loop waits at most 4000 ms from open. Each remote call has a 10000 ms timeout and no retry.
- The exact unavailable line in the system prompt: `Your list tools are unavailable right now: the Alfred server can't be reached; check Tailscale is on and the Mac is awake.`
- When a remote tool name clashes with a local one, the remote tool is renamed `server_<name>`.
- The server token is stored encrypted with the existing `KeyCipher`, like the API key.
- Android rules from M1 still hold: package `co.dbdigital.alfred`, Hilt, UK English, `unitTests.isReturnDefaultValues = true`.
- Build env:
  - `JAVA_HOME=/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home`
  - `ANDROID_HOME=/opt/homebrew/share/android-commandlinetools`
  - Rust via `rustup` in `~/.cargo/bin`.
- Commit trailer: `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`

## Review Focus

1. **A replayed or duplicated push after a dropped connection.** It must not create duplicate items or bump anything twice in a way that matters. Tested in Task 4: `replayed_push_is_idempotent`.
2. **Voice adds to a list that doesn't exist.** The reply names the existing lists and suggests creating one; no silent auto-create. Tested in Task 3: `add_item_unknown_list_names_existing`.
3. **The server is unreachable mid-conversation, after the tools were listed.** The call times out at 10 s as an `isError` result; nothing crashes or hangs. Tested in Task 6: `callTimesOutAsErrorResult`.
4. **The app is offline, an item is ticked, then the app is killed.** The edit stays dirty in Room and is pushed on the next sync. Tested in Task 7: `dirtyRowsSurviveAndArePushedNextSync`.
5. **A server URL with a trailing slash, or no scheme.** Normalised to `https://…/` and saved, or rejected with a clear message. Tested in Task 5: `serverUrlNormalised`.

---

### Task 1: Rust toolchain, server scaffold, config, auth, store schema (DEV-113)

**Files:**
- Create:
  - `server/Cargo.toml`, `server/.env.example`, `server/README.md`
  - `server/src/main.rs`, `server/src/lib.rs`, `server/src/config.rs`, `server/src/auth.rs`, `server/src/db.rs`
  - `server/migrations/0001_init.sql`
- Modify: root `.gitignore` (add `server/target/`, `server/.env`, `server/data/`)
- Test: `server/tests/http.rs`

**Interfaces:**
- Produces:
  - `pub struct Config { pub bind: SocketAddr, pub token: String, pub database: PathBuf }` and `Config::from_env() -> anyhow::Result<Config>`. A missing `ALFRED_TOKEN`, or one shorter than 32 characters, is an error.
  - `pub async fn open_db(path: &Path) -> anyhow::Result<SqlitePool>` creates the parent folder and runs migrations. `open_memory_db()` is for tests.
  - `pub fn app(state: AppState) -> axum::Router`, where `AppState { pool: SqlitePool, token: Arc<str> }`.
  - `GET /health` returns `200 "ok"` with no auth. Everything else goes through `auth::require_token` middleware.
- Migration: tables `lists`, `items` with the columns in the spec, plus table `meta(key TEXT PRIMARY KEY, value INTEGER)` holding the `rev` counter. Indexes on `rev` and `items.list_id`.

- [ ] **Step 1: Install Rust** (Dan approved installs for M2): `curl --proto '=https' --tlsv1.2 -sSf https://sh.rustup.rs | sh -s -- -y`. Expected: `~/.cargo/bin/cargo --version` prints a version.
- [ ] **Step 2: Write failing tests** in `server/tests/http.rs`, driving `app()` with `tower::ServiceExt::oneshot`:
  - `health_needs_no_token` → 200, body "ok"
  - `missing_token_is_401_empty_body`: `GET /api/sync?since=0` with no header → 401, empty body
  - `wrong_token_is_401`
  - `config_rejects_short_token`: `Config` built from a 10-character token → `Err`
- [ ] **Step 3: Run** `cd server && cargo test`. Expected: compile failure / FAIL.
- [ ] **Step 4: Implement** config, auth (constant-time compare via `subtle` or `constant_time_eq`), db and router. `main.rs` loads `.env` via dotenvy, opens the DB, binds, and logs the bind address only (never the token). `/api/sync` can return 501 for now behind auth.
- [ ] **Step 5: Run** `cargo test && cargo clippy --all-targets -- -D warnings && cargo fmt --check`. Expected: all pass.
- [ ] **Step 6: Write `server/README.md`:** build/run, token generation (`openssl rand -hex 32`), `.env` setup, and Tailscale. Dan installs Tailscale on the Mac and phone; then run `tailscale serve --bg 8787`, and the URL is `https://<mac>.<tailnet>.ts.net`. Note that the server is unreachable while the Mac sleeps. Also cover moving to Linux: copy the binary, `.env` and the db.
- [ ] **Step 7: Commit** — `feat(server): scaffold Rust server with config, auth and schema (DEV-113)`

---

### Task 2: List store and name matching (DEV-115)

**Files:**
- Create: `server/src/store.rs`, `server/src/matching.rs`
- Test: unit tests in both files (`#[cfg(test)]`), using `open_memory_db()`

**Interfaces:**
- Consumes: `SqlitePool`, schema from Task 1.
- Produces (in `store.rs`; every write takes `next_rev` inside one transaction):
  - `pub struct List { id, name, rev: i64, created_at: i64, updated_at: i64, deleted_at: Option<i64> }`, with `Serialize`/`Deserialize` and snake_case fields.
  - `pub struct Item { id, list_id, text, done: bool, due_date: Option<String>, notes: Option<String>, position: f64, rev, created_at, updated_at, deleted_at }`, with the same derives.
  - `create_list(pool, name) -> Result<CreateOutcome>`, where `CreateOutcome::{Created(List), Exists(List)}`.
  - `live_lists(pool) -> Result<Vec<(List, i64 /*open count*/)>>`
  - `add_item(pool, list_id, text, due_date, notes) -> Result<Item>` (position = max+1)
  - `open_items(pool, list_id, include_done: bool) -> Result<Vec<Item>>`, ordered by position.
  - `set_done(pool, item_id, done) -> Result<Item>`
  - `delete_item(pool, item_id) -> Result<()>`
  - `delete_list(pool, list_id) -> Result<()>` (cascades a tombstone to every item, each with its own rev)
  - `changes_since(pool, since: i64) -> Result<(i64 /*max rev*/, Vec<List>, Vec<Item>)>`
- In `matching.rs`:
  - `pub fn normalise(s: &str) -> String`
  - `pub enum Match<T> { One(T), None, Ambiguous(Vec<T>) }`
  - `pub fn find<'a, T>(query: &str, candidates: &'a [T], name: impl Fn(&T) -> &str) -> Match<&'a T>`
  - Steps run in order: exact normalised match, then containment either way, then strsim Levenshtein ≤ 2. More than one hit at a step is `Ambiguous`.

- [ ] **Step 1: Write failing tests:**
  - `normalise("  Shopping List! ") == "shopping"`
  - `find("shopping", ["Shopping list","To-do"]) is One("Shopping list")`
  - `find("shoping", …)` is One (typo within distance 2)
  - `find("milk", ["Milk shake list","Oat milk"])` is `Ambiguous` (both contain "milk", neither is exact)
  - `find("", …)` and `find("list", …)` (normalises to empty) are `None`
  - `rev_increases_on_every_write`: create, add, set_done, delete → strictly increasing revs.
  - `delete_list_tombstones_items_with_own_rev`
  - `create_list_existing_name_returns_exists`: "shopping" vs existing "Shopping list" → `Exists`
  - `create_list_after_delete_makes_new`: a new id is created.
  - `changes_since_includes_tombstones`
- [ ] **Step 2: Run** `cargo test`. Expected: FAIL.
- [ ] **Step 3: Implement.** Write `next_rev` as an `UPDATE meta SET value = value + 1 WHERE key='rev' RETURNING value` inside the caller's transaction.
- [ ] **Step 4: Run** `cargo test && cargo clippy --all-targets -- -D warnings`. Expected: PASS.
- [ ] **Step 5: Commit** — `feat(server): list store with rev counter and fuzzy name matching (DEV-115)`

---

### Task 3: MCP endpoint and tools (DEV-113, DEV-115)

**Files:**
- Create: `server/src/mcp/mod.rs`, `server/src/mcp/system.rs` (`ping`), `server/src/mcp/lists.rs`
- Modify: `server/src/lib.rs` (mount the rmcp streamable-HTTP service at `/mcp` behind auth)
- Test: `server/tests/mcp.rs`

**Interfaces:**
- Consumes: the store and matching functions from Task 2.
- Produces: MCP server name `alfred`. Tools and replies, exactly:
  - `ping` {}: replies "pong".
  - `list_lists` {}: "Shopping (3), To-do (5)", or "You have no lists yet."
  - `create_list` {name}: "Created the Shopping list." or "You already have a list called Shopping."
  - `add_item` {list, text, due_date?, notes?}: "Added milk to Shopping."
    - Unknown list → isError "There's no list called X. Your lists are: A, B. Create one first?"
    - No lists at all → "There's no list called X, and you have no lists yet."
  - `list_items` {list, include_done?}: "Shopping: 1. milk, 2. eggs (due Fri 5 Dec)". Empty → "Shopping is empty."
  - `complete_item` {list, item}: "Ticked off milk."
  - `remove_item` {list, item}: "Removed milk from Shopping."
  - `item` accepts a number string ("2") from `list_items` order, or fuzzy text.
  - Any ambiguity → isError "Did you mean: A, B?"
  - `due_date` is an ISO date `YYYY-MM-DD`; invalid → isError "due_date must be a date like 2026-12-05."
- Schemas follow the Global Constraints.

- [ ] **Step 1: Write failing tests**, posting JSON-RPC to `/mcp` through the router (with the token). Do `initialize` first, carrying the session header rmcp returns.
  - `tools_list_has_all_seven_and_no_forbidden_keywords`: the names match the list above; no schema text contains `minimum`/`maximum`/`minLength`/`maxLength`.
  - `ping_pongs`
  - `add_then_list_items_round_trip`: create "Shopping list", add "milk" via list "shopping", then `list_items` contains "1. milk".
  - `add_item_unknown_list_names_existing`: isError, and the text contains "Your lists are: Shopping list".
  - `complete_by_number_and_by_text`
  - `ambiguous_item_lists_candidates`: items "milk" and "oat milk", item "milk" → One("milk") by the exact step. Item "mil" → ambiguous (both contain it) → "Did you mean".
  - `mcp_requires_token`: 401 without it.
- [ ] **Step 2: Run** `cargo test --test mcp`. Expected: FAIL.
- [ ] **Step 3: Implement** with rmcp's `#[tool_router]`/`#[tool]` macros and `StreamableHttpService`, nested in axum under `/mcp`. Check the current rmcp docs and examples for exact names; let the compiler correct you.
- [ ] **Step 4: Run** `cargo test && cargo clippy --all-targets -- -D warnings`. Expected: PASS.
- [ ] **Step 5: Manual check:** `cargo run` with a `.env`, then `npx @modelcontextprotocol/inspector`, connect to `http://127.0.0.1:8787/mcp` with the bearer header, and call `ping`. Record the result in the commit message.
- [ ] **Step 6: Commit** — `feat(server): MCP endpoint with ping and list tools (DEV-113, DEV-115)`

---

### Task 4: REST sync API (DEV-115)

**Files:**
- Create: `server/src/api.rs`
- Modify: `server/src/lib.rs` (replace the 501), `server/src/store.rs` (add `apply_pushed_item`)
- Test: `server/tests/sync.rs`

**Interfaces:**
- Produces:
  - `GET /api/sync?since=<i64>` → `SyncResponse { rev: i64, lists: Vec<List>, items: Vec<Item> }`
  - `POST /api/sync` with `PushRequest { since: i64, items: Vec<Item> }` → `SyncResponse` from `since`.
  - `store::apply_pushed_item(tx, item: &Item) -> Result<Applied>`, where `Applied::{Applied, IgnoredTombstoned, Unchanged}`.
    - `Unchanged` when the content matches the server row exactly (makes replays idempotent: no new rev).
    - Applied rows get a new rev and the server `updated_at`. The client's `rev`/`created_at`/`updated_at` are ignored.
    - A new id inserts with the client's id. The position is kept if given, otherwise max+1.

- [ ] **Step 1: Write failing tests:**
  - `get_since_zero_returns_everything`
  - `get_since_rev_returns_only_newer`
  - `push_new_item_inserts_with_client_id`
  - `push_edit_applies_and_bumps_rev`
  - `push_to_tombstoned_item_ignored`
  - `push_to_item_in_deleted_list_ignored`
  - `replayed_push_is_idempotent`: same push twice → the second returns no new rev for that item, and the item count is unchanged.
  - `push_delete_tombstones`
  - `sync_requires_token`
- [ ] **Step 2: Run** `cargo test --test sync`. Expected: FAIL.
- [ ] **Step 3: Implement.** Apply the whole push in one transaction.
- [ ] **Step 4: Run** the full `cargo test`, clippy and fmt. Expected: PASS.
- [ ] **Step 5: Commit** — `feat(server): REST sync API with rev-based changes (DEV-115)`

---

### Task 5: Android server settings and MCP client (DEV-114)

**Files:**
- Modify: `data/SettingsRepository.kt` (add `serverUrl: String?`, `serverToken: String?` to `AlfredSettings` with default null, plus `setServer(url: String?, token: String?)`), `ui/settings/SettingsScreen.kt` + `SettingsViewModel.kt` (a "Alfred server" section: URL field, masked token field, a Save button, and a "Test connection" button that calls ping)
- Create: `remote/ServerUrl.kt`, `remote/McpClient.kt`, `remote/HttpMcpClient.kt`
- Test: `test/.../remote/ServerUrlTest.kt`, `test/.../remote/HttpMcpClientTest.kt` (MockWebServer), `test/.../data/SettingsRepositoryTest.kt` (server round trip)

**Interfaces:**
- Produces:
  - `fun normaliseServerUrl(input: String): Result<String>`
    - Trims and adds `https://` if there's no scheme. Rejects `http://` unless the host is `127.0.0.1` or `localhost`.
    - Strips the path and trailing slashes, and returns a base like `https://mac.tailnet.ts.net`.
  - `interface McpClient { suspend fun listTools(): List<ToolDefinition>; suspend fun callTool(name: String, args: JsonObject): ToolResult; suspend fun close() }`
  - `class HttpMcpClient(baseUrl: String, token: String, http: OkHttpClient)`:
    - POSTs JSON-RPC to `$baseUrl/mcp`: `initialize`, then `notifications/initialized`, then `tools/list` / `tools/call`.
    - Sends `Authorization: Bearer` and `Accept: application/json, text/event-stream`.
    - Keeps the `Mcp-Session-Id` header and parses either a JSON or an SSE response body.
    - MCP result → `ToolResult(textParts, isError)`. HTTP 401 → throws `McpAuthException`. IO/timeouts throw.
  - Ruling for the builder: use this minimal JSON-RPC client rather than the Kotlin SDK (the spec allows the fallback). It's a few hundred lines, testable with MockWebServer, and avoids an extra dependency stack. Record that in the commit.

- [ ] **Step 1: Write failing tests:**
  - `serverUrlNormalised`:
    - `"mac.tail.ts.net/"` → `https://mac.tail.ts.net`
    - `"https://mac.tail.ts.net/mcp"` → base without `/mcp`
    - `"http://mac.tail.ts.net"` → failure
  - `initializeThenListToolsSendsSessionHeader`
  - `parsesSseResponse`
  - `toolsCallMapsTextAndIsError`
  - `unauthorizedThrowsMcpAuthException`
  - `serverSettingsRoundTripTokenEncrypted`
- [ ] **Step 2: Run** `./gradlew :app:testDebugUnitTest`. Expected: FAIL.
- [ ] **Step 3: Implement.** Add `okhttp` (already transitive via the Anthropic SDK; declare it explicitly) and `mockwebserver` (test) to the catalog.
- [ ] **Step 4: Run** the full `./gradlew :app:testDebugUnitTest :app:assembleDebug`. Expected: PASS.
- [ ] **Step 5: Commit** — `feat(android): server settings and minimal MCP client (DEV-114)`

---

### Task 6: Remote tools in Alfred's conversation (DEV-114)

**Files:**
- Create: `remote/McpToolSource.kt`, `remote/RemoteStatus.kt`
- Modify: `tools/ToolRegistry.kt` (clash renaming for remote sources), `di/ToolsModule.kt` (registry = local + remote), `assistant/ConversationController.kt` (prefetch on start; include the unavailable line), `llm/SystemPrompt.kt` (`dynamic(now, remoteUnavailable: Boolean = false)`)
- Test: `test/.../remote/McpToolSourceTest.kt`, `test/.../tools/ToolRegistryTest.kt`, `test/.../assistant/ConversationControllerTest.kt`, `test/.../llm/SystemPromptTest.kt`

**Interfaces:**
- Consumes: `McpClient`, settings.
- Produces:
  - `class McpToolSource(clientFactory: (url, token) -> McpClient, settings: SettingsRepository, scope)`, implementing `ToolSource` with id `"server"`.
  - `fun prefetch()` starts a fresh `listTools` (a new conversation each overlay open).
  - `suspend fun awaitTools(deadlineMs: Long): List<ToolDefinition>` returns the cached list, or empty after the deadline.
  - `val status: StateFlow<RemoteStatus>`, where `RemoteStatus::{NotConfigured, Ok, Unavailable}`.
  - `listTools()` returns the prefetched tools, or empty while `Unavailable`/`NotConfigured`.
  - `callTool` wraps `withTimeout(10_000)`. A timeout or IO failure → `ToolResult(["The Alfred server didn't answer."], isError = true)`.
  - `val usedListTool: StateFlow<Boolean>` is set when any remote call succeeds (Task 8 uses it to trigger a sync).
  - `ToolRegistry`: when a later source's tool name clashes and that source's id is `"server"`, expose it as `server_<name>` and route calls back to the original name.
  - `SystemPrompt.dynamic(now, remoteUnavailable)` appends the exact unavailable line (Global Constraints) when true.
  - `ConversationController.start()` calls `remote.prefetch()`. Before the first loop run it awaits the tools with a deadline of 4000 ms from overlay open, then passes `remoteUnavailable = status == Unavailable`.

- [ ] **Step 1: Write failing tests:**
  - `listsToolsFromClient`
  - `unreachableServerGivesNoToolsAndUnavailable`: the client throws IOException → empty list, status Unavailable, no crash.
  - `notConfiguredGivesNoTools`
  - `callTimesOutAsErrorResult`: a fake client delays 11 s under virtual time → isError, with "The Alfred server didn't answer."
  - `clashingRemoteToolRenamedAndRouted`
  - `dynamicAddsUnavailableLine`
  - `controllerPassesUnavailableWhenServerDown`: the system text given to the provider contains "can't be reached".
- [ ] **Step 2: Run.** Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** the full suite and assemble. Expected: PASS.
- [ ] **Step 5: Device check (Dan):**
  - Settings → server URL and token → Test connection says "Connected".
  - "Ping the Alfred server" → Alfred says pong.
  - With the server stopped: alarms still work, and Alfred says the list tools are unavailable.
- [ ] **Step 6: Commit** — `feat(android): use the Alfred server's tools in conversations (DEV-114)`

---

### Task 7: Room cache and sync engine (DEV-116)

**Files:**
- Create: `lists/ListsDatabase.kt` (Room db `alfred.db`; entities `ListEntity`, `ItemEntity` with `dirty: Boolean`; DAOs), `lists/SyncApi.kt` (OkHttp client for `/api/sync`), `lists/ListsRepository.kt`, `lists/SyncWorker.kt`, `di/ListsModule.kt`
- Test: `test/.../lists/ListsRepositoryTest.kt` (Robolectric + in-memory Room, or a fake DAO; builder's choice per spec) and `test/.../lists/SyncApiTest.kt` (MockWebServer)

**Interfaces:**
- Produces:
  - `ListsRepository`:
    - `fun lists(): Flow<List<ListSummary>>`, where `ListSummary(id, name, openCount)`
    - `fun items(listId): Flow<List<ItemEntity>>`
    - `suspend fun addItem(listId, text)`, `suspend fun setDone(itemId, done)`, `suspend fun deleteItem(itemId)`. Each writes Room as dirty with a new UUIDv7 or edits, then calls `requestSync()`.
    - `suspend fun sync(): SyncResult` (`Ok` / `Offline` / `NotConfigured` / `AuthFailed`), behind a `Mutex`.
    - `val lastSyncFailed: StateFlow<Boolean>`
  - Sync steps:
    1. Read the dirty items.
    2. `POST /api/sync {since, items}`.
    3. Upsert the response rows into Room. A response row replaces the local row unless the local row is dirty and was edited after the push started.
    4. Clear `dirty` on the pushed rows that the response confirms.
    5. Store the `rev` as `since` in DataStore.
  - `requestSync()` enqueues a unique WorkManager one-off job (`"alfred-sync"`, connectivity constraint, `KEEP`) running `sync()`. It isn't enqueued when not configured.

- [ ] **Step 1: Write failing tests:**
  - `firstSyncPullsEverything`
  - `localAddIsDirtyThenPushedAndCleared`
  - `tombstoneFromServerRemovesFromFlow`
  - `dirtyRowsSurviveAndArePushedNextSync`: the API fails (Offline) → the row stays dirty. The next sync succeeds → pushed, `dirty = false`.
  - `authFailureReported`
  - `sinceAdvancesToReturnedRev`
  - `syncApiParsesSnakeCase` (MockWebServer)
- [ ] **Step 2: Run.** Expected: FAIL.
- [ ] **Step 3: Implement.** Room needs KSP; the app already uses KSP for Hilt. Use `HiltWorker` for the worker.
- [ ] **Step 4: Run** the full suite and assemble. Expected: PASS.
- [ ] **Step 5: Commit** — `feat(android): Room cache and rev-based list sync (DEV-116)`

---

### Task 8: Lists screens and sync triggers (DEV-116)

**Files:**
- Create: `ui/lists/ListsOverview.kt`, `ui/lists/ListDetailScreen.kt`, `ui/lists/ListsViewModel.kt`
- Modify:
  - `ui/home/HomeScreen.kt`: the setup checklist sits at the top until complete, then folds to a "Setup" link; the lists overview sits below it.
  - `MainActivity.kt`: route `list/{id}`. Call `requestSync()` on app start.
  - `assistant/AlfredSession.kt` or the controller's close path: when `McpToolSource.usedListTool` is true at close, call `requestSync()`.
- Test: `test/.../ui/lists/ListsViewModelTest.kt`

**Interfaces:**
- Consumes: `ListsRepository`, `McpToolSource.usedListTool`.
- Copy:
  - No server configured: "Connect the Alfred server in Settings to see your lists."
  - No lists: "No lists yet. Ask Alfred to create one."
  - Offline note: "Offline. Showing saved lists."
- List detail: items in position order with not-done items first; a tick box toggles `setDone`; swipe to delete; a bottom text field plus an "Add" button calls `addItem`.

- [ ] **Step 1: Write failing tests:**
  - `overviewShowsNotConfiguredMessage`
  - `overviewShowsOfflineWhenLastSyncFailed`
  - `tickCallsSetDone`
  - `addIgnoresBlankText`
- [ ] **Step 2: Run.** Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** the full suite and assemble. Then install with `./gradlew :app:installDebug` if a device is attached.
- [ ] **Step 5: Device check (Dan):**
  - "Create a shopping list" → "Add milk to the shopping list" → the app shows Shopping (1).
  - Tick milk in the app → "What's on my shopping list?" → empty.
  - Airplane mode: tick and untick, reopen the app → the edit is kept, and syncs when back online.
- [ ] **Step 6: Commit** — `feat(android): lists screens with offline edits (DEV-116)`

---

### Task 9: Docs and acceptance checklist

**Files:**
- Modify: `android/README.md` (server settings, Tailscale on the phone, an M2 checklist), `server/README.md` (an MCP Inspector check)

- [ ] **Step 1: Add the M2 acceptance checklist** to `android/README.md`, copying the acceptance criteria from DEV-113 to DEV-116 with the Claude-app criteria marked "Deferred (Claude app not in M2)", plus the device checks from Tasks 6 and 8.
- [ ] **Step 2: Run** `cd server && cargo test && cargo clippy --all-targets -- -D warnings && cargo fmt --check`, and `cd android && ./gradlew :app:testDebugUnitTest :app:assembleDebug`. Expected: all green.
- [ ] **Step 3: Commit** — `docs: M2 setup and acceptance checklist`
