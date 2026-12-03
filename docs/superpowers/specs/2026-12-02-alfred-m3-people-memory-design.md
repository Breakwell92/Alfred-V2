# Alfred V2 — Milestone 3 (people and memory) design

Date: 2026-12-02
Linear: project P-DEV-9, milestone "M3: People and memory", tickets DEV-117, DEV-118, DEV-119, DEV-120, DEV-121.
Builds on M2: `docs/superpowers/specs/2026-12-02-alfred-m2-rust-server-design.md` (server, rev sync, Room cache, MCP client).

## Intent

Alfred should know the people in Dan's life and lasting facts about Dan, use them without being asked, and let Dan see and correct everything it remembers. People are the core record that birthdays (M4), gift ideas and facts hang off.

## Decisions Dan made

- **Automatic fact extraction runs on the phone**, using a cheap model (Haiku) when the overlay closes. The server needs no Claude key, and transcripts never go to the server.
- **The shape below is approved:**
  - It reuses M2's server, rev sync and Room cache.
  - The phone builds the memory summary from its cache, so no summary endpoint is needed.
  - A "pinned" marker selects the core facts that go into the prompt.
  - There are no embeddings.

## Goals

1. People with nicknames, relationship, birthday and notes; gift ideas per person. Voice tools, and an app screen to read and edit (DEV-117).
2. Memory facts by key, where a new value replaces the old one and a short history is kept. Voice tools to remember, recall, forget and list (DEV-118).
3. Lasting facts mentioned in passing are saved automatically after each conversation and marked as extracted (DEV-119).
4. Pinned facts and key people go into the prompt at the start of each conversation, within a size cap, with no added wait (DEV-120).
5. An app screen to see, search, filter, edit, pin and delete facts (DEV-121).

## Non-goals

- Birthday reminders and notifications (M4). Birthdays are stored now so M4 can use them.
- Travel time ("How long to get home?" can only check that Alfred knows the home address; journeys are M6).
- Embeddings or semantic search.
- The Claude app connector.
- Contacts import from the phone.

## Anti-goals

- Saving one-off requests or chit-chat as facts ("set an alarm" must create nothing).
- Two facts for the same thing ("I've moved" must update the address fact).
- A deleted fact that Alfred still recalls.
- Transcripts stored on the server or kept on the phone after extraction.
- The overlay waiting on the server or on extraction.

## Approaches considered

| Approach | Trade-off | Outcome |
|---|---|---|
| **Extraction on the phone (Haiku), saved through the phone's cache and sync** | No server key; transcripts stay off the server; works offline via the queue. Lost only if the phone dies before the job runs. | **Chosen by Dan.** |
| Extraction on the server (as ticket) | More central, but needs a server Claude key and transcripts on the Mac. | Not chosen. |
| Server endpoint for the memory summary | Adds a network wait to every overlay open; the phone already caches every fact. | Dropped. |
| Embeddings for recall | Not needed at this size; the ticket says text search first. | Dropped. |

## Server (`server/`)

### Tables (new migration; same conventions as M2)
These follow the M2 conventions: UUIDv7 ids, `rev`, `created_at`/`updated_at`, and a `deleted_at` tombstone. Every write takes the next global `rev` inside a `BEGIN IMMEDIATE` transaction.

- **`people`**
  - Fields: `name`; `nicknames` (a JSON array of strings); `relationship` (nullable free text such as "sister" or "mum"); `birthday_month` and `birthday_day` (both nullable, set together); `birthday_year` (nullable); `notes` (nullable).
  - Names are unique among live people by normalised name.
- **`gift_ideas`**
  - Fields: `person_id`; `idea`; `notes` (nullable); `bought` (bool).
  - Deleting a person tombstones their gift ideas, and their facts' `person_id` is set to null.
- **`facts`**
  - Fields: `key`; `value`; `person_id` (nullable); `source` (`said` or `extracted`); `pinned` (bool).
  - `key` is unique among live facts.
- **`fact_history`**
  - Fields: `fact_id`, `value`, `source`, `replaced_at`.
  - Keeps the last 5 previous values per fact. It isn't synced and is visible only through `recall_fact`.
  - **History is written on every value change**, whatever caused it: an MCP tool, a pushed edit from the app, an extracted fact, or a key-clash merge. (My call.)

### Matching
- **People:** match `person` arguments against names and nicknames using M2's `matching::find`: exact match first, then whole words, then typos only on words of 5+ letters.
- **"My …" relationships:** an argument like "my mum" has "my " stripped and is then matched against `relationship` as well. More than one hit is an error that lists the candidates.
- **Fact keys:** normalised to snake_case on the server. Lowercase, swap spaces, hyphens and other non-alphanumerics for `_`, collapse repeated `_`, and trim `_` from the ends. So "Car Reg" becomes `car_reg`.

### MCP tools
Strict-schema rules from M2 apply: no numeric or length keywords, and optional fields stay out of `required`. Replies are short spoken sentences.

**People:**
- `add_person {name, relationship?, nicknames?, birthday?, notes?}`
  - `birthday` is `"MM-DD"` or `"YYYY-MM-DD"`.
  - Reply: "Added Kate, your sister, birthday 14 March."
- `update_person {person, name?, relationship?, nicknames?, birthday?, notes?}`
  - Nicknames are replaced.
  - **An empty string clears a field.** For example, `birthday: ""` removes a wrong birthday. The tool description says so. (My call; strict schemas can't express null well.)
  - Reply: "Updated Kate."
- `find_person {person}`
  - Replies with name, relationship, birthday, nicknames, notes and count of unbought gift ideas.
- `list_people {}`
  - Reply: "Kate (sister), Mum (mum), …" or "You haven't told me about anyone yet."

**Gift ideas:**
- `add_gift_idea {person, idea, notes?}` → "Saved a gift idea for Kate: a pottery class."
- `list_gift_ideas {person, include_bought?}` → numbered unbought ideas.
- `mark_gift_bought {person, idea}` → "Marked the pottery class as bought."
  - `idea` is matched by number or text, the same way as list items.

**Facts:**
- `remember_fact {key, value, person?, pinned?}`
  - Saves with `source = said`. If the key exists, the old value moves to history and the reply is "Updated your car reg."; otherwise "I'll remember your car reg."
  - The tool description lists example keys, such as `car_reg`, `home_address`, `work_address`, `partner_name`, `shoe_size`, `wifi_password_home`, `doctor_name`.
  - Keys are global, so **facts about another person put the person in the key**, e.g. `kate_shoe_size`, with `person` set to link it. (My call.)
  - The description also tells Claude to:
    - reuse existing keys (call `list_facts` when unsure);
    - set `pinned` only for facts that matter in most conversations (name, home, key people).
- `recall_fact {query}`
  - Exact key match first, else text search over keys and values (whole-word, case-insensitive).
  - Returns up to 5 "key: value" lines, plus "(was X until 3 Nov)" when there's history.
- `forget_fact {key}` → "Forgotten your car reg." The fact is tombstoned.
- `list_facts {}` → keys only, comma-separated, or "I haven't remembered anything yet."

### Sync API (extends M2's `/api/sync`)
- **`GET`** returns `{ rev, lists, items, people, gift_ideas, facts }`.
- **`POST`** accepts `{ since, items?, people?, gift_ideas?, facts? }` with M2's rules for every entity:
  - changes apply in the order they arrive;
  - a tombstone wins;
  - a replayed push is idempotent;
  - every pushed row is confirmed by a 2xx.
- **Fact key clash on push.** A pushed *new* fact whose key matches a live fact with a different id:
  1. The server applies it as an update to the existing fact, writing history.
  2. It stores the pushed id as a tombstone.
  3. The response contains both rows, so the phone ends up with the canonical one.
- **Pushed facts keep their `source`.** The phone sends `extracted` for extracted facts and `said` for manual edits in the app.
- **Person name clash on push.** A pushed *new* person whose normalised name matches a live person with a different id is merged into the existing person (my call). The merge:
  1. Applies the pushed non-empty fields as updates.
  2. Tombstones the pushed id.
  3. Re-points any gift ideas or facts in the same push that reference the pushed id to the existing id.
- To make that rare, the app's add-person form also refuses a name that already exists in the cache ("You already have Kate.").

## Android (`android/`)

### Cache and sync
- Room gains `PersonEntity`, `GiftIdeaEntity` and `FactEntity`, which mirror the server columns plus `dirty` and `localVersion`. They use the M2 sync engine's rules: tombstones win, a dirty row isn't overwritten unless the incoming row is a tombstone, and `since` comes from the response.
- One sync covers all entities. The repositories expose Flows and edit methods; each edit writes a dirty row and calls `requestSync()`.

### People screen (DEV-117)
- **Navigation:** a bottom navigation bar with Lists, People and Memory. The setup checklist stays at the top of Lists, as in M2.
- **People list:** each person shows name, relationship and birthday ("14 Mar").
- **Person detail:** shows every field and lets you edit them. The gift ideas section can add an idea, tick it bought or swipe it away. Deleting a person asks for confirmation.
- **Add person:** a FAB opens a simple form.

### Memory review screen (DEV-121)
- **List:** each fact shows key and value (keys shown readably: `car_reg` → "Car reg"). Each row also shows its source as a "Said" or "Extracted" chip, a pin icon, and when it was last updated.
- **Search** across keys and values, plus a filter chip for **Extracted only**.
- **Tap to edit** the value, or toggle pinned. Saving from the app sets `source = said`, since Dan confirmed it.
- **Swipe to delete** a fact. Once deleted it's gone from recall and from the prompt.
- **Add fact** isn't needed in M3; voice covers it.

### Memory in the prompt (DEV-120)
- **Summary builder.** `MemorySummary.build(facts, people): String` builds the summary from the Room cache when the overlay opens, so there's no network call. It contains:
  - pinned facts as "Car reg: AB12 CDE" lines;
  - a "People:" line listing each person with a relationship as "Kate (sister)".
- **Size cap.** The cap is **1,200 characters**:
  - Pinned facts are added in `updated_at` order, newest first, until the cap.
  - People are added after them, also until the cap.
  - The summary is omitted entirely when empty.
- **Placement.** The summary goes into the conversation's dynamic system text after the date and time, headed "What you know about Dan:".
- **Prompt rule.** The static prompt gains one line: use these facts when relevant, use `recall_fact` for anything else, and never say a fact is remembered unless a tool confirmed it.

### Automatic extraction (DEV-119)
- **Queueing.** When a conversation ends:
  - Skip conversations where Dan said nothing, or that only used alarm, calendar or time tools.
  - For the rest, save the transcript, as Dan and Alfred text turns only, to a Room table `pending_extractions`.
  - Then enqueue the WorkManager job `"alfred-extract"`, which needs a network connection and retries with backoff.
- **The worker** runs these steps:
  1. Read the pending transcripts.
  2. For each one, call **`claude-haiku-5-5`** through the existing Anthropic client with structured output (`output_config.format` JSON schema): `{ facts: [{ key, value, person? }] }`.
  3. The prompt includes the existing fact keys and values, and the people's names. It tells the model to:
     - return only lasting facts about Dan, or about people he knows, that he stated;
     - never include requests, plans for today, or chit-chat;
     - reuse an existing key when updating;
     - return an empty list when there's nothing.
  4. Write each fact into Room as a dirty `FactEntity` with `source = extracted`, following the rules below (all my calls).
     - **Existing key:**
       - A fact whose key already exists in Room updates that row, even if it was `said`. Saying "I've got a new car, the reg is XY34 ZZZ" must update `car_reg` (acceptance criterion).
       - The old value goes to history on the server.
       - The fact's `pinned` flag is kept.
       - Its `source` becomes `extracted`, so the change shows up under "Extracted only" for review.
     - **Same value:** an extracted fact with the same value as the existing one changes nothing.
     - **Deleted keys:** a key Dan deleted can come back only if a *later* conversation states it again. The worker only sees that conversation's transcript, so an old deletion is never undone by old talk.
     - **Person:**
       - `person` is matched on the phone against cached names and nicknames: case-insensitive, whole name, with "my X" also matching `relationship`.
       - No match, or several matches, stores the fact without a person link.
       - Extraction never creates people.
  5. Delete the pending transcript and call `requestSync()`.
  6. Log what changed (keys only) under `Alfred/Memory`.
- **Effect on sync.** If the server is down, the facts stay dirty and sync later. That's M2's offline path, so no new queue is needed.
- **Failures.** A transcript is dropped after 3 failed attempts, logged and deleted. It's never kept indefinitely.
- **Cost guard.** At most 6,000 transcript characters per extraction, keeping the most recent turns.

## Testing
- **Server:**
  - Unit tests for key normalisation, person matching (name, nickname, "my mum"), the history cap of 5, and cascades.
  - MCP tests for every tool's exact replies and errors.
  - Sync tests for every new entity: round trip, tombstones, replay, and the fact key-clash merge.
- **Android:**
  - JVM tests for the repositories and sync merging of the new entities.
  - `MemorySummary` tests: cap, ordering, empty case.
  - Extraction worker tests with a fake LLM provider: an empty result writes nothing; an existing key updates rather than duplicates; the transcript is deleted after success and dropped after 3 failures.
  - ViewModel tests for the people and memory screens: edit sets `said`, delete, filter.
- **On the phone:** every ticket's acceptance criteria, as in M1 and M2.

## Order of work
1. Server people and gift ideas.
2. Server facts and history.
3. Sync API for the new entities.
4. Android cache and sync for the new entities.
5. People screen and bottom navigation.
6. Memory review screen.
7. Memory summary in the prompt.
8. Extraction worker.
9. Docs and checklist.

## Left to the builder
- Exact Compose layouts within plain Material 3.
- Haiku extraction prompt wording, within the rules above.
- Whether nicknames are stored as a JSON array or a separate table (JSON array preferred).
