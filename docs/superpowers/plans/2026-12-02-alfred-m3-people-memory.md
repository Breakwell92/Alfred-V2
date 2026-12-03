# Alfred V2 M3 (people and memory) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Alfred remembers Dan's people (with gift ideas) and facts about Dan. He saves them by voice or picks them up automatically after a conversation, uses pinned facts in every conversation, and Dan can review and edit all of it in the app.

**Architecture:**
- The Rust server gains people, gift ideas, facts and fact history tables, MCP tools for them, and the existing `/api/sync` grows to carry them.
- The Android app caches them in Room (migrating the M2 database) and gets People and Memory screens behind a bottom bar.
- The phone builds a memory summary from its cache for the prompt, and runs Haiku extraction in a WorkManager job when a conversation ends.

**Tech Stack:** As in M2. Server: Rust, axum, rmcp, sqlx/SQLite. Android: Kotlin, Compose, Hilt, Room, WorkManager, OkHttp, and the Anthropic Java SDK for Haiku with structured output.

**Spec:** `docs/superpowers/specs/2026-12-02-alfred-m3-people-memory-design.md` (with M2's spec for existing conventions).

## Global Constraints

- **M2 server conventions** hold for every new table:
  - UUIDv7 text ids
  - `rev` / `created_at` / `updated_at` / `deleted_at`
  - every write takes the next global `rev` inside `BEGIN IMMEDIATE`
  - tombstones win
  - replayed pushes are idempotent
  - a 2xx confirms every pushed row
- **Strict MCP schemas.** No `minimum`/`maximum`/`multipleOf`/`minLength`/`maxLength`, and optional fields stay out of `required`. Replies are short spoken sentences, exactly as the spec words them.
- **Uniqueness.**
  - Fact keys: unique among live facts, normalised to snake_case.
  - People: unique among live people by normalised name.
- **Fact history.** Keep the last 5 values per fact, written on **every** value change from any path.
- **Clearing fields.** An empty string clears an optional field in `update_person`.
- **Cascades.** Deleting a person tombstones their gift ideas and sets `person_id = null` on their facts (each with its own rev).
- **Room migration.** The Room database must migrate from version 1 (M2: lists, items) to version 2 without data loss. Never use destructive migration.
- **Memory summary.**
  - Cap: **1,200 characters**.
  - Heading: `What you know about Dan:`.
  - Pinned facts first, newest `updated_at` first, as `Car reg: AB12 CDE` lines. Then a `People:` line of `Kate (sister)` entries for people with a relationship.
  - Omitted when empty. Placed in the dynamic system text after the date and time.
- **Static prompt line**, added exactly: `Use what you know about Dan when it helps. For anything else, use recall_fact. Never say you've remembered something unless a tool confirmed it.`
- **Extraction.**
  - Model `claude-haiku-5-5`, with structured output `{ facts: [{ key, value, person? }] }`.
  - At most 6,000 transcript characters, keeping the most recent turns.
  - WorkManager job `"alfred-extract"`, which needs a network connection and retries with backoff. Give up after 3 failed attempts, logging and deleting the transcript.
  - Log keys only, under `Alfred/Memory`.
- **Extraction skips** conversations where Dan said nothing, and conversations whose only tool calls were `get_current_time`, `set_alarm`, `show_alarms`, `list_events` or `create_event`.
- **Extraction rules:**
  - An existing key updates that row, even when it was `said`. The source becomes `extracted` and `pinned` is kept.
  - The same value changes nothing.
  - Extraction never creates people.
  - Person matching: case-insensitive whole name or nickname, or "my X" against `relationship`. No match, or more than one, means the fact has no person link.
- **Facts edited in the app** get `source = said`.
- **Navigation:** bottom bar with Lists / People / Memory. The setup checklist stays at the top of Lists.
- **Build env and commit trailer as in M2:**
  - `JAVA_HOME=/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home`
  - `ANDROID_HOME=/opt/homebrew/share/android-commandlinetools`
  - `~/.cargo/bin/cargo`
  - Trailer: `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`

## Review Focus

1. **Updating an M2 install loses lists.** The phone already has M2 data in Room v1. After upgrading, lists and items must still be there. Tested in Task 4: `migration1To2KeepsListsAndItems` (Room `MigrationTestHelper`, or a Robolectric open-old-then-new test).
2. **Voice says "my mum" when two people have relationship "mum".** Alfred asks which one rather than guessing. Tested in Task 1: `my_mum_ambiguous_lists_candidates`.
3. **Extraction returns a fact for a key Dan deleted, in the same sync window.** The fact is created fresh (new id). It doesn't resurrect the tombstoned row or fail the push. Tested in Task 8: `extractedFactForDeletedKeyCreatesNewRow`.
4. **A fact value containing a newline or a very long value would bloat the summary.** Values are flattened to one line and each line is truncated to 200 characters with "…". Tested in Task 7: `longAndMultilineValuesAreFlattened`.
5. **The extraction model returns malformed or empty JSON.** Nothing is written, the transcript counts one failed attempt, and nothing crashes. Tested in Task 8: `malformedExtractionCountsAsFailure`.

---

### Task 1: Server people and gift ideas (DEV-117)

**Files:**
- Create: `server/migrations/0002_people_memory.sql` (people, gift_ideas, facts, fact_history; facts are used in Task 2), `server/src/people.rs` (store functions), `server/src/mcp/people.rs` (tools)
- Modify: `server/src/lib.rs`, `server/src/mcp/mod.rs` (register the tools), `server/src/matching.rs` (no change expected; reuse `find_in`)
- Test: unit tests in `people.rs`; `server/tests/mcp_people.rs`

**Interfaces:**
- Produces:
  - `Person { id, name, nicknames: Vec<String>, relationship: Option<String>, birthday_month: Option<i64>, birthday_day: Option<i64>, birthday_year: Option<i64>, notes: Option<String>, rev, created_at, updated_at, deleted_at }`, serde snake_case, with `nicknames` serialised as a JSON array.
  - `GiftIdea { id, person_id, idea, notes: Option<String>, bought: bool, rev, created_at, updated_at, deleted_at }`
  - Store functions:
    - `add_person(pool, NewPerson) -> Result<AddOutcome>`, where `AddOutcome::{Added(Person), Exists(Person)}`
    - `update_person(pool, id, PersonPatch) -> Result<Person>`. `PersonPatch` fields are `Option<String>`, where `Some("")` clears.
    - `live_people(pool) -> Result<Vec<Person>>`
    - `delete_person(pool, id) -> Result<()>`, with cascades.
    - `add_gift_idea(pool, person_id, idea, notes) -> Result<GiftIdea>`
    - `gift_ideas(pool, person_id, include_bought) -> Result<Vec<GiftIdea>>`
    - `set_bought(pool, id, bought) -> Result<GiftIdea>`
  - `fn resolve_person(query: &str, people: &[Person]) -> Match<&Person>`
    - Strips a leading "my ".
    - Matches name and nicknames via `matching::find_in`, then falls back to `relationship` (exact normalised).
  - `fn parse_birthday(s: &str) -> Result<(Option<i64>, i64, i64)>` accepts `MM-DD` or `YYYY-MM-DD`, validating month and day.
  - The MCP tools and replies are exactly as the spec words them. Birthdays are spoken as "14 March".

- [ ] **Step 1: Write failing tests:**
  - `add_person_reply_and_exists`: "Added Kate, your sister, birthday 14 March." Adding again gives "You already have Kate."
  - `my_mum_matches_relationship`
  - `my_mum_ambiguous_lists_candidates`: two people with relationship "mum" → isError "Did you mean: Jean, Pat?"
  - `nickname_matches`
  - `update_person_empty_string_clears_birthday`
  - `parse_birthday_rejects_13_40`
  - `gift_idea_add_list_mark_bought`
  - `delete_person_cascades_gift_ideas_and_unlinks_facts`, each change with its own rev.
  - `schemas_have_no_forbidden_keywords`
- [ ] **Step 2: Run** `cd server && ~/.cargo/bin/cargo test`. Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** `cargo test && cargo clippy --all-targets -- -D warnings && cargo fmt --check`. Expected: PASS.
- [ ] **Step 5: Commit** — `feat(server): people and gift ideas with MCP tools (DEV-117)`

---

### Task 2: Server facts and history (DEV-118)

**Files:**
- Create: `server/src/facts.rs`, `server/src/mcp/facts.rs`
- Modify: `server/src/mcp/mod.rs`
- Test: unit tests in `facts.rs`; `server/tests/mcp_facts.rs`

**Interfaces:**
- Consumes: `people::resolve_person`, migration 0002.
- Produces:
  - `Fact { id, key, value, person_id: Option<String>, source: String /* "said" | "extracted" */, pinned: bool, rev, created_at, updated_at, deleted_at }`
  - `fn normalise_key(s: &str) -> String` (spec rule; `"Car Reg!"` → `car_reg`)
  - Store functions:
    - `upsert_fact(tx, key, value, person_id, source, pinned: Option<bool>) -> Result<UpsertOutcome>`
      - `UpsertOutcome::{Created(Fact), Updated(Fact), Unchanged(Fact)}`
      - Writes history on a value change and caps history at 5.
      - `pinned: None` keeps the current value.
    - `forget_fact(pool, key) -> Result<bool>`
    - `search_facts(pool, query) -> Result<Vec<(Fact, Vec<HistoryEntry>)>>`
      - Exact key first, else whole-word case-insensitive over key and value, max 5.
    - `live_facts(pool)`
  - Tools: `remember_fact`, `recall_fact`, `forget_fact`, `list_facts`, with replies exactly as the spec.
    - The `remember_fact` description contains the example keys, the per-person key rule (`kate_shoe_size`) and the pinning guidance.
    - Recall shows history as "(was X until 3 Nov)".

- [ ] **Step 1: Write failing tests:**
  - `normalise_key_cases`
  - `remember_then_update_writes_history`: replies "I'll remember your car reg." then "Updated your car reg."
  - `history_capped_at_five`
  - `same_value_is_unchanged_no_rev`
  - `recall_by_key_and_search`
  - `recall_shows_history`
  - `forget_tombstones_and_recall_misses`
  - `list_facts_empty_reply`
  - `remember_with_person_links`
- [ ] **Step 2: Run.** Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** the full cargo test, clippy and fmt. Expected: PASS.
- [ ] **Step 5: Commit** — `feat(server): memory facts with history and MCP tools (DEV-118)`

---

### Task 3: Sync API for people, gift ideas and facts

**Files:**
- Modify: `server/src/api.rs` (`SyncResponse` gains `people`, `gift_ideas`, `facts`; `PushRequest` gains optional `people`, `gift_ideas`, `facts`; validation), `server/src/store.rs` (`changes_since` covers the new tables, or a new `sync.rs` aggregates them), plus `apply_pushed_*` functions for each entity
- Test: `server/tests/sync_m3.rs`

**Interfaces:**
- Produces:
  - **GET and POST:** both return `{ rev, lists, items, people, gift_ideas, facts }`.
  - **Pushed rows:** `PushedPerson` / `PushedGiftIdea` / `PushedFact` make `rev`/`created_at`/`updated_at` optional, as M2's `PushedItem` does.
  - **Apply order in one transaction:** people, then gift ideas, then facts, then items.
  - **Person name clash:** a new pushed person whose normalised name matches a live person merges into that person.
    - Non-empty pushed fields win.
    - The pushed id is stored as a tombstone.
    - Gift ideas and facts in the same push that reference the pushed id are re-pointed.
  - **Fact key clash:** a new pushed fact whose key matches a live fact applies as an update via `upsert_fact`, which writes history. The pushed id is stored as a tombstone.
  - **Pushed fact edits:** go through `upsert_fact`, so history is always written.
  - **Unknown references:** a gift idea for an unknown or tombstoned person is ignored. A fact with an unknown `person_id` is stored with `person_id = null`.

- [ ] **Step 1: Write failing tests:**
  - `get_includes_new_entities`
  - `push_person_roundtrip`
  - `push_person_name_clash_merges_and_repoints_gift`
  - `push_fact_key_clash_updates_existing_with_history`
  - `push_fact_edit_writes_history`
  - `push_gift_for_deleted_person_ignored`
  - `replay_idempotent_all_entities`
  - `m2_push_without_new_fields_still_works`
- [ ] **Step 2: Run.** Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** the full cargo suite. Expected: PASS.
- [ ] **Step 5: Commit** — `feat(server): sync people, gift ideas and facts`

---

### Task 4: Android cache, migration and sync for the new entities

**Files:**
- Modify: `lists/ListsDatabase.kt` (version 2: `PersonEntity`, `GiftIdeaEntity`, `FactEntity`, plus `PendingExtractionEntity(id, transcript, attempts, createdAt)` for Task 8, with DAOs and `MIGRATION_1_2`), `lists/SyncApi.kt` (new DTOs; `push` takes a `PushBatch`), `lists/ListsRepository.kt` (the sync step collects dirty rows of every entity and applies the response to every entity under the M2 rules)
- Create: `people/PeopleRepository.kt`, `memory/MemoryRepository.kt`
- Test: `test/.../lists/MigrationTest.kt`, `test/.../people/PeopleRepositoryTest.kt`, `test/.../memory/MemoryRepositoryTest.kt`, plus updates to the existing sync tests

**Interfaces:**
- Produces:
  - `data class PushBatch(val since: Long, val items: List<SyncItem>, val people: List<SyncPerson>, val giftIdeas: List<SyncGiftIdea>, val facts: List<SyncFact>)`
  - **`PeopleRepository`:**
    - `people(): Flow<List<PersonEntity>>` (live, sorted by name)
    - `person(id): Flow<PersonEntity?>`
    - `giftIdeas(personId): Flow<List<GiftIdeaEntity>>`
    - `suspend fun addPerson(name, relationship?, birthday?): AddResult`, where `AddResult::{Added, AlreadyExists}`. The cache check is case-insensitive on the normalised name.
    - `updatePerson(...)`, `deletePerson(id)` (cascades locally like the server), `addGiftIdea(personId, idea)`, `setBought(id, bought)`, `deleteGiftIdea(id)`
  - **`MemoryRepository`:**
    - `facts(): Flow<List<FactEntity>>` (live, newest first)
    - `suspend fun editFact(id, value, pinned)`, which sets `source = "said"`
    - `suspend fun deleteFact(id)`
    - `suspend fun upsertExtracted(key, value, personId?): ExtractOutcome`, where `ExtractOutcome::{Created, Updated, Unchanged}`. Task 8 uses it.
    - `suspend fun snapshot(): Pair<List<FactEntity>, List<PersonEntity>>`

- [ ] **Step 1: Write failing tests:**
  - `migration1To2KeepsListsAndItems`
  - `pushBatchIncludesDirtyPeopleFactsGifts`
  - `serverTombstoneWinsForPerson`
  - `addPersonRefusesExistingName`
  - `deletePersonCascadesLocally`
  - `editFactSetsSaid`
  - `upsertExtractedUpdatesExistingKeyKeepsPinned`
  - `upsertExtractedSameValueUnchanged`
  - `syncApiParsesNewEntities` (MockWebServer)
- [ ] **Step 2: Run** `./gradlew :app:testDebugUnitTest`. Expected: FAIL.
- [ ] **Step 3: Implement.** Bump the Room version to 2 with `MIGRATION_1_2` (CREATE TABLE statements matching the entities) and export the schema.
- [ ] **Step 4: Run** the full `:app:testDebugUnitTest :app:assembleDebug`. Expected: PASS.
- [ ] **Step 5: Commit** — `feat(android): cache and sync people, gift ideas and facts`

---

### Task 5: Bottom navigation and People screens (DEV-117)

**Files:**
- Create: `ui/people/PeopleScreen.kt`, `ui/people/PersonDetailScreen.kt`, `ui/people/AddPersonSheet.kt`, `ui/people/PeopleViewModel.kt`
- Modify: `MainActivity.kt` (a `NavigationBar` with Lists / People / Memory; routes `people`, `person/{id}`, `memory`), `ui/home/HomeScreen.kt` (becomes the Lists tab content)
- Test: `test/.../ui/people/PeopleViewModelTest.kt`

**Interfaces:**
- Copy:
  - Empty people list: "No one yet. Tell Alfred about someone, or tap + to add them."
  - Duplicate name: "You already have Kate."
  - Delete confirmation: "Delete Kate and their gift ideas?" with the buttons "Delete" and "Cancel".
  - Birthday display: "14 Mar"; with a year: "14 Mar 1990".
- Person detail: editable name, relationship, nicknames (comma-separated field), birthday (day and month pickers plus an optional year) and notes. Gift ideas: an add field, a tick box for bought, and swipe to delete.

- [ ] **Step 1: Write failing tests:**
  - `addDuplicateShowsMessage`
  - `birthdayFormatting`
  - `deleteRequiresConfirmation` (the VM exposes a pending-delete state)
  - `nicknamesParsedFromCommaList`
- [ ] **Step 2: Run.** Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** the full suite and assemble. Install if a device is attached; `logcat -b crash` should be empty on launch.
- [ ] **Step 5: Commit** — `feat(android): people screens and bottom navigation (DEV-117)`

---

### Task 6: Memory review screen (DEV-121)

**Files:**
- Create: `ui/memory/MemoryScreen.kt`, `ui/memory/MemoryViewModel.kt`
- Test: `test/.../ui/memory/MemoryViewModelTest.kt`

**Interfaces:**
- Consumes: `MemoryRepository`.
- Behaviour:
  - Keys are displayed humanised (`car_reg` → "Car reg").
  - A "Said" / "Extracted" chip, a pin icon, and "Updated 3 Dec".
  - A search field (keys and values, case-insensitive) and an "Extracted only" filter chip.
  - Tap opens an edit dialog (value plus a pinned switch, with Save and Cancel). Swipe deletes.
  - Empty state: "Alfred hasn't remembered anything yet."

- [ ] **Step 1: Write failing tests:**
  - `humaniseKey`
  - `searchMatchesKeyAndValue`
  - `extractedOnlyFilter`
  - `saveEditSetsSaidAndPinned`
  - `deleteRemoves`
- [ ] **Step 2: Run.** Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** the full suite and assemble. Install if attached.
- [ ] **Step 5: Commit** — `feat(android): memory review screen (DEV-121)`

---

### Task 7: Memory summary in the prompt (DEV-120)

**Files:**
- Create: `memory/MemorySummary.kt`
- Modify: `llm/SystemPrompt.kt` (the static line; `dynamic(now, remoteUnavailable, memory: String?)`), `assistant/ConversationController.kt` (build the summary once at `start()` from `MemoryRepository.snapshot()` and pass it on every turn)
- Test: `test/.../memory/MemorySummaryTest.kt`, `test/.../llm/SystemPromptTest.kt`, `test/.../assistant/ConversationControllerTest.kt`

**Interfaces:**
- Produces: `object MemorySummary { fun build(facts: List<FactEntity>, people: List<PersonEntity>, cap: Int = 1200): String? }`, following the Global Constraints format. Each fact line is flattened to one line and truncated to 200 characters with "…".

- [ ] **Step 1: Write failing tests:**
  - `onlyPinnedFactsNewestFirst`
  - `peopleLineOnlyWithRelationship`
  - `respectsCap`
  - `emptyGivesNull`
  - `longAndMultilineValuesAreFlattened`
  - `staticPromptHasMemoryLine`
  - `controllerIncludesSummaryInDynamicText`
- [ ] **Step 2: Run.** Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** the full suite and assemble.
- [ ] **Step 5: Commit** — `feat(android): pinned memory in the prompt (DEV-120)`

---

### Task 8: Automatic fact extraction (DEV-119)

**Files:**
- Create: `memory/FactExtractor.kt`, `memory/ExtractionWorker.kt` (uses the `pending_extractions` table and DAO from Task 4)
- Modify: `assistant/ConversationController.kt` or `AlfredSession.kt` (on conversation end, enqueue when not skipped), `llm/claude/ClaudeProvider.kt` or a small `llm/claude/ClaudeExtraction.kt` (one structured-output call; SDK types stay in `llm/claude`)
- Test: `test/.../memory/FactExtractorTest.kt`, `test/.../memory/ExtractionWorkerTest.kt`, `test/.../assistant/ConversationControllerTest.kt`

**Interfaces:**
- Consumes: `MemoryRepository.upsertExtracted`, `PeopleRepository.people()`, settings (API key).
- Produces:
  - `interface FactExtractor { suspend fun extract(transcript: String, existing: List<FactEntity>, people: List<PersonEntity>): List<ExtractedFact> }`
  - `data class ExtractedFact(val key: String, val value: String, val person: String?)`
  - `ClaudeFactExtractor` calls `claude-haiku-5-5` with `output_config.format` json_schema and `max_tokens` 1024.
  - `fun shouldExtract(history: List<Message>): Boolean`
  - `fun matchPerson(name: String?, people: List<PersonEntity>): String?` returns a person id or null.
  - The worker processes each pending transcript in turn:
    1. Extract the facts.
    2. Apply each one with `upsertExtracted`.
    3. Delete the transcript.
    4. Call `requestSync()`.

    On failure it increments `attempts`; at 3 attempts it deletes the transcript and logs.
- Transcript format: `Dan: …` and `Alfred: …` lines, trimmed to the last 6,000 characters.

- [ ] **Step 1: Write failing tests:**
  - `skipsAlarmOnlyConversation`
  - `skipsWhenDanSaidNothing`
  - `extractsAndUpdatesExistingKey`
  - `emptyResultWritesNothing`
  - `extractedFactForDeletedKeyCreatesNewRow`
  - `matchPersonByNicknameAndMyRelationship`
  - `ambiguousPersonUnlinked`
  - `transcriptDeletedAfterSuccess`
  - `droppedAfterThreeFailures`
  - `malformedExtractionCountsAsFailure`
  - `transcriptTrimmedTo6000KeepingRecent`
- [ ] **Step 2: Run.** Expected: FAIL.
- [ ] **Step 3: Implement.** Find the exact SDK structured-output builder names with `javap` against the anthropic-java jar; don't guess.
- [ ] **Step 4: Run** the full suite and assemble. Install if attached.
- [ ] **Step 5: Commit** — `feat(android): extract memory facts after conversations (DEV-119)`

---

### Task 9: Docs and acceptance checklist

**Files:**
- Modify: `android/README.md` (M3 checklist), `server/README.md` (new tools list)

- [ ] **Step 1: Write the M3 acceptance checklist.** Copy the acceptance criteria of DEV-117 to DEV-121 as checkboxes. Mark "How long to get home?" as "Partly: Alfred should know your home address; journey time comes in M6." Then add device checks:
  - pin a fact in the app, then ask about it in a new conversation without saying it
  - mention a new fact in passing, close the overlay, wait, and see it under "Extracted only"
  - delete a fact in the app, and Alfred no longer recalls it
- [ ] **Step 2: Run** both full suites (cargo test, clippy and fmt; gradle test and assemble). Expected: green.
- [ ] **Step 3: Commit** — `docs: M3 setup and acceptance checklist`
