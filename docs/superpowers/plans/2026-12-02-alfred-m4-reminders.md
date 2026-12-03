# Alfred V2 M4 (reminders and birthdays) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Dan sets reminders by voice. They fire as notifications with Done and Snooze, even with the app closed. Birthdays from People give a heads-up with gift ideas and a notification on the day.

**Architecture:**
- The Rust server gains a `reminders` table, five MCP tools (four for reminders, plus `upcoming_birthdays`), and `reminders` in `/api/sync`.
- The phone caches reminders in Room v3. One `ReminderScheduler` turns reminders and People birthdays into exact alarms, using a pure planner so the decisions can be unit tested.
- Notification actions write to Room and sync later. All repeat maths lives on the phone.

**Tech Stack:** As in M3, with `chrono-tz` added on the server and `java.time` on the phone. Server: Rust, axum, rmcp, sqlx/SQLite, chrono. Android: Kotlin, Compose, Hilt, Room, WorkManager, AlarmManager, NotificationCompat.

**Spec:** `docs/superpowers/specs/2026-12-02-alfred-m4-reminders-design.md` (M2 and M3 specs for existing conventions).

## Global Constraints

- **M2/M3 server conventions** for the new table:
  - UUIDv7 text ids
  - `rev`, `created_at`, `updated_at`, `deleted_at`; every time is epoch milliseconds, as for the existing tables
  - each write takes the next global `rev` inside `BEGIN IMMEDIATE`
  - a tombstone wins
  - a replayed push is idempotent
  - a 2xx confirms every pushed row
- **Zone.**
  - Europe/London, fixed. Never the device zone.
  - Server: `ALFRED_TZ`, default `Europe/London`, parsed with `chrono-tz`.
  - Phone: `ZoneId.of("Europe/London")`.
  - `due_local` (naive ISO `YYYY-MM-DDTHH:MM`) is the source of truth. `due_at` is always derived from it in that zone.
- **Repeat values:** exactly `none`, `daily`, `weekly`, `monthly`, `yearly`.
- **Monthly and yearly repeats** take the day of month from `anchor_local`, clamped to the month's last day (the 31st becomes 30 April, then 31 May).
- **Fire time** is `due_at` with no snooze; with a snooze it is `snoozed_until` for a one-off reminder and `min(snoozed_until, due_at)` for a repeating one.
- **Repeating reminders advance when they fire.** The new due time is the next occurrence strictly after now, so missed occurrences are skipped. **Done** sets `done_at` only on one-off reminders. Done and firing both clear `snoozed_until`.
- **Snooze** defaults to **60 minutes**.
- **Birthdays:**
  - Both notifications fire at **09:00** London time.
  - The heads-up comes `headsUpDays` before the birthday: default **7**, range **0–30**, and 0 turns it off.
  - The heads-up is skipped if its date has passed but the birthday hasn't.
  - **29 February** becomes **28 February** in non-leap years.
  - Up to **3** unbought gift ideas are shown.
- **Strict MCP schemas.** No `minimum`/`maximum`/`multipleOf`/`minLength`/`maxLength`, and optional fields stay out of `required`. Replies are short spoken sentences.
- **Past time refusal:** exactly `That time has already passed.`
- **Room migration.** Migrate from version 2 to version 3 without data loss. Never use destructive migration.
- **Notified keys:**
  - reminders: `r:<reminderId>:<fireAtEpochMillis>`
  - birthdays: `b:<personId>:<yyyy-mm-dd>:<headsup|day>`, where the date is the occurrence date the notification is for
- **Notification channels:** `reminders` (IMPORTANCE_HIGH, "Reminders") and `birthdays` (IMPORTANCE_DEFAULT, "Birthdays").
- **Periodic sync:** every **30 minutes**, needing a network connection, as unique periodic work named `alfred-periodic-sync` (KEEP).
- **Commit trailer:** `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`.
- **Build env:**
  - `JAVA_HOME=/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home`
  - `ANDROID_HOME=/opt/homebrew/share/android-commandlinetools`
  - Cargo is at `~/.cargo/bin/cargo`.

## Review Focus

1. **A reminder for a time that doesn't exist or happens twice on clock-change night** (01:30 on the last Sunday in March or October). Expected: a gap time moves forward an hour (02:30 BST); an ambiguous time takes the first (BST) instant. Pinned in Task 1 and Task 5.
2. **A reminder cancelled by voice after its alarm was scheduled.** Expected: once the tombstone syncs, the alarm is cancelled, and if it fires anyway nothing is shown. Pinned in Task 6 and Task 7.
3. **The phone off for three days with a daily reminder.** Expected: one catch-up notification, and the reminder moves to the next future occurrence. Not three notifications. Pinned in Task 6 and Task 7.
4. **A person deleted, or their birthday changed, after a birthday alarm was scheduled.** Expected: no notification for the stale date. The receiver re-checks against the cache when the alarm fires. Pinned in Task 7.
5. **Done tapped on a reminder the server has already deleted, or tapped twice.** Expected: no crash and no resurrected reminder; the tombstone still wins after sync. Pinned in Task 7.

---

### Task 1: Server — reminders table, zone and store

**Files:**
- Create: `server/migrations/0004_reminders.sql`, `server/src/time.rs`, `server/src/reminders.rs`
- Modify: `server/Cargo.toml` (add `chrono-tz`), `server/src/config.rs` (field `tz: chrono_tz::Tz` from `ALFRED_TZ`), `server/src/lib.rs` (`AppState.tz`, `mod time; mod reminders;`), `server/src/main.rs`, `server/.env.example` (`ALFRED_TZ=Europe/London`), and every `AppState { .. }` in `server/tests/` (add `tz: chrono_tz::Europe::London`)
- Test: `server/src/time.rs` and `server/src/reminders.rs` unit tests, `server/tests/reminders.rs`

**Interfaces:**
- Produces:
  - `time::parse_local(s: &str, tz: Tz) -> anyhow::Result<(NaiveDateTime, i64)>`. Takes `YYYY-MM-DDTHH:MM` (seconds optional and ignored) and returns the naive time plus epoch ms. A gap time moves forward by the gap; an ambiguous time takes the earlier instant.
  - `time::spoken_when(at_ms: i64, now_ms: i64, tz: Tz) -> String`: "today at 4pm", "tomorrow at 9:30am", "Saturday 14 March at 9am" (the year is added only when it differs from now).
  - `reminders::Reminder` (serde): `id, text, anchor_local: String, due_local: String, due_at: i64, repeat: String, person_id: Option<String>, snoozed_until: Option<i64>, done_at: Option<i64>, rev, created_at, updated_at, deleted_at: Option<i64>`
  - `reminders::NewReminder { text: String, when_local: String, repeat: String, person_id: Option<String> }`
  - `reminders::add_reminder(pool, tz, new: NewReminder, now_ms: i64) -> Result<Reminder>` sets `anchor_local = due_local = when`. It errors with exactly `That time has already passed.` when `due_at <= now_ms`, and with `Repeat must be one of none, daily, weekly, monthly or yearly.` for a bad repeat value.
  - `reminders::live_reminders(pool) -> Result<Vec<Reminder>>` returns the reminders that are not deleted and not done, ordered by fire time.
  - `reminders::fire_at(r: &Reminder) -> i64`
  - `reminders::snooze(pool, id, until_ms) -> Result<Reminder>`
  - `reminders::cancel(pool, id) -> Result<()>` (tombstones the reminder)
  - `people::delete_person_in` also nulls `person_id` on that person's reminders, each with its own rev.

- [ ] **Step 1: Write failing tests**
  - `time::tests`:
    - `parse_local("2027-03-28T01:30", London)` gives the instant for 02:30 BST
    - `parse_local("2027-10-31T01:30", London)` gives the BST instant (00:30 UTC)
    - `parse_local("tomorrow", London)` is an error
  - `spoken_when` cases: today at 4pm, tomorrow at 9:30am, and a date next week formatted `Saturday 14 March at 9am`
  - `tests/reminders.rs`:
    - `add_then_live_lists_it`
    - `past_time_refused` (error text exactly `That time has already passed.`)
    - `bad_repeat_refused`
    - `snooze_sets_until_and_fire_at_is_min`
    - `cancel_tombstones_with_new_rev`
    - `deleting_person_nulls_reminder_person_id`
    - `done_reminders_not_live`
- [ ] **Step 2: Run** `~/.cargo/bin/cargo test --manifest-path server/Cargo.toml reminders time`. Expected: FAIL (missing modules).
- [ ] **Step 3: Implement** the migration (table `reminders` with the columns above, `repeat TEXT NOT NULL DEFAULT 'none'`, and an index on `rev`), the config field, and the modules.
- [ ] **Step 4: Run** `~/.cargo/bin/cargo test --manifest-path server/Cargo.toml`. Expected: all pass, including the existing 124.
- [ ] **Step 5: Commit** `feat(server): reminders table, London time and store (DEV-122)`

### Task 2: Server — sync reminders

**Files:**
- Modify: `server/src/api.rs` (`PushedReminder`; `SyncResponse.reminders`; `PushRequest.reminders`, defaulting null to empty like the M3 collections; `validate_reminder`), `server/src/sync.rs` (`Changes.reminders`, `apply_pushed_reminder`)
- Test: `server/tests/sync_m4.rs`

**Interfaces:**
- Consumes: `reminders::Reminder`, `time::parse_local` (Task 1)
- Produces:
  - Wire shape, the same field names as `Reminder`: `GET` returns `{ rev, lists, items, people, gift_ideas, facts, reminders }`, and `POST` accepts `reminders?`.
  - `sync::apply_pushed_reminder(tx, tz, pushed: &Reminder) -> Result<Applied>`. The server re-derives `due_at` from `due_local` with its own zone and ignores the client's `due_at`. A pushed `person_id` that is unknown or merged resolves through M3's `resolve_person`, and becomes null if the person is gone.

- [ ] **Step 1: Write failing tests** in `tests/sync_m4.rs`:
  - `pull_includes_reminders_since_rev`
  - `push_new_reminder_created`
  - `push_done_sets_done_at`
  - `push_advanced_repeat_updates_due_and_rederives_due_at` (push `due_local` for a BST date with a deliberately wrong `due_at`, then expect the London-derived value)
  - `push_after_server_cancel_is_ignored_tombstone_wins`
  - `replayed_push_is_idempotent` (no new rev)
  - `push_with_merged_person_id_points_at_survivor`
  - `bad_repeat_is_400`
- [ ] **Step 2: Run** `~/.cargo/bin/cargo test --manifest-path server/Cargo.toml --test sync_m4`. Expected: FAIL.
- [ ] **Step 3: Implement** following `apply_pushed_gift`'s shape.
- [ ] **Step 4: Run** the full server suite. Expected: PASS.
- [ ] **Step 5: Commit** `feat(server): sync reminders`

### Task 3: Server — reminder and birthday MCP tools

**Files:**
- Create: `server/src/mcp/reminders.rs`, `server/src/birthdays.rs`
- Modify: `server/src/mcp/mod.rs` (`Alfred` holds `tz`; `Alfred::new(pool, tz)`; `service(pool, tz)`; adds `+ Self::reminders_router()`), `server/src/lib.rs`
- Test: `server/tests/mcp_reminders.rs`, `server/src/birthdays.rs` unit tests

**Interfaces:**
- Consumes: Task 1 store and time, `people::live_people`, `people::gift_ideas`, `people::resolve_person`, `matching::find`
- Produces:
  - Tools (argument structs follow the `mcp/people.rs` style; the doc comments are the descriptions):
    - `add_reminder { text, when, repeat?, person? }`. `when` is described as `Local date and time in Europe/London as YYYY-MM-DDTHH:MM, e.g. 2027-01-05T16:00`. Reply: `I'll remind you to call the garage today at 4pm.`, and for a repeat, `… every day at 9am`, `every week on Monday at 9am`, `every month on the 31st at 9am`, `every year on 14 March at 9am`.
    - `list_reminders { from?, to? }`. Local dates `YYYY-MM-DD`; the default is today through today+7. Overdue reminders first (`Overdue: call the garage, yesterday at 4pm.`), then upcoming ones in fire order. Empty reply: `You've no reminders between those dates.`
    - `cancel_reminder { reminder }`. Matches `text` with `matching::find`. Ambiguous: `Which one: A, or B?`. None: `I couldn't find a reminder like that.` (plus M2's `did_you_mean` when there are suggestions). Reply: `Cancelled: call the garage.`
    - `snooze_reminder { reminder, minutes? }`. Default 60. Reply: `Snoozed until 5pm.`
    - `upcoming_birthdays { days? }`. Default 30. Each line: `Kate, Saturday 14 March, in 9 days, turning 40. Gift ideas: book, scarf.` "Turning" only when the year is known; at most 3 gift ideas, unbought only. Empty reply: `No birthdays in the next 30 days.`
  - `birthdays::next_birthday(month: u32, day: u32, today: NaiveDate) -> NaiveDate`. The 29 February to 28 February rule applies; today counts as upcoming.

- [ ] **Step 1: Write failing tests**
  - `birthdays::tests`:
    - `feb29_in_non_leap_year_is_feb28`
    - `feb29_in_leap_year_is_feb29`
    - `today_counts`
    - `past_this_year_rolls_to_next`
    - `dec31_from_jan1_window` (year rollover)
  - `tests/mcp_reminders.rs` (MCP harness as in `tests/mcp_people.rs`):
    - `add_reminder_reply_today_at_4pm`
    - `add_reminder_past_is_error`
    - `add_reminder_with_person_links_it`
    - `add_reminder_monthly_reply`
    - `list_reminders_overdue_first_then_upcoming`
    - `list_reminders_empty_reply`
    - `cancel_ambiguous_lists_both`
    - `cancel_unknown_reply`
    - `snooze_default_60`
    - `upcoming_birthdays_turning_and_gifts`
    - `upcoming_birthdays_skips_bought_and_caps_three`
    - `upcoming_birthdays_empty`
    - `tools_list_contains_five_new_tools_with_strict_safe_schemas` (no numeric or length keywords, optionals not required)
- [ ] **Step 2: Run** `~/.cargo/bin/cargo test --manifest-path server/Cargo.toml --test mcp_reminders birthdays`. Expected: FAIL.
- [ ] **Step 3: Implement.** Use the tool clock through an injectable `now` so tests can pin "today" (follow any existing clock seam; otherwise add `Alfred.now: fn() -> i64` defaulting to `store::now_ms`).
- [ ] **Step 4: Run** the full server suite. Expected: PASS.
- [ ] **Step 5: Commit** `feat(server): reminder and upcoming birthday tools (DEV-122, DEV-124)`

### Task 4: Android — Room v3, reminder sync and repository

**Files:**
- Modify: `lists/MemoryTables.kt` or create `reminders/ReminderTables.kt` (`ReminderEntity`, `NotifiedEntity` table `reminder_notified(key PK, fired_at)`, `BirthdaySnoozeEntity` table `birthday_snooze(key PK, until)`), `lists/ListsDatabase.kt` (version 3, `MIGRATION_2_3`, new DAOs), `lists/SyncApi.kt` (`SyncReminder`; `SyncResponse.reminders: List<SyncReminder>?`; `PushBatch.reminders`), `lists/SyncDao.kt`, `lists/SyncEngine.kt` (`toWire`/`toEntity`; reminders pushed and pulled with the same dirty and `localVersion` rules; null `reminders` from an old server keeps them dirty), `di/ListsModule.kt`
- Create: `reminders/ReminderRepository.kt`
- Test: `lists/MigrationTest.kt` (add 2→3), `lists/SyncApiTest.kt`, `reminders/ReminderRepositoryTest.kt`

**Interfaces:**
- Produces:
  - `ReminderEntity(id, text, anchorLocal: String, dueLocal: String, dueAt: Long, repeat: String, personId: String?, snoozedUntil: Long?, doneAt: Long?, rev, createdAt, updatedAt, deletedAt: Long?, dirty: Boolean = false, localVersion: Long = 0)`, with column names in snake_case as in M3.
  - `ReminderRepository`:
    - `val live: Flow<List<ReminderEntity>>` (not deleted, not done, ordered by fire time)
    - `suspend fun get(id: String): ReminderEntity?`
    - `suspend fun markDone(id: String, now: Instant)`
    - `suspend fun snooze(id: String, until: Instant)`
    - `suspend fun advance(id: String, newDueLocal: LocalDateTime, newDueAt: Instant)`
    - `suspend fun cancel(id: String)`
    - `suspend fun wasNotified(key: String): Boolean`
    - `suspend fun markNotified(key: String, at: Instant)`
    - `suspend fun birthdaySnoozes(): Map<String, Instant>`
    - `suspend fun snoozeBirthday(key: String, until: Instant)`
    - `suspend fun clearBirthdaySnooze(key: String)`
  - Every edit writes a dirty row, bumps `localVersion` and calls `requestSync()`. Edits on a missing or tombstoned row are no-ops.

- [ ] **Step 1: Write failing tests**
  - `MigrationTest.migrate2To3_keepsPeopleAndAddsReminderTables`
  - `SyncApiTest.parsesRemindersAndToleratesMissingField`
  - `ReminderRepositoryTest`:
    - `markDone_setsDoneAtAndDirty`
    - `markDone_onTombstoned_isNoOp`
    - `markDone_twice_isHarmless`
    - `snooze_setsUntil`
    - `advance_clearsSnooze`
    - `notifiedKeysPersist`
    - `incomingTombstoneBeatsDirtyDone`
- [ ] **Step 2: Run** `cd android && ./gradlew :app:testDebugUnitTest --tests '*Migration*' --tests '*SyncApi*' --tests '*ReminderRepository*'`. Expected: FAIL.
- [ ] **Step 3: Implement**, exporting the v3 schema JSON as for v2.
- [ ] **Step 4: Run** `./gradlew :app:testDebugUnitTest`. Expected: PASS.
- [ ] **Step 5: Commit** `feat(android): cache and sync reminders (Room v3)`

### Task 5: Android — occurrence maths

**Files:**
- Create: `reminders/Occurrences.kt`
- Test: `reminders/OccurrencesTest.kt`

**Interfaces:**
- Produces (pure, zone `ALFRED_ZONE = ZoneId.of("Europe/London")`):
  - `fun nextOccurrence(anchorLocal: LocalDateTime, dueLocal: LocalDateTime, repeat: String, after: Instant): LocalDateTime?` returns the first occurrence strictly after `after`, or null for `none`.
  - `fun toInstant(local: LocalDateTime): Instant` follows the same gap and overlap rule as the server.
  - `fun birthdayOn(month: Int, day: Int, year: Int): LocalDate`, with the 29 February rule.
  - `fun nextBirthday(month: Int, day: Int, today: LocalDate): LocalDate`, where today counts.

- [ ] **Step 1: Write failing tests**
  - `daily_keeps_9am_across_spring_and_autumn_change`
  - `weekly_adds_seven_days`
  - `monthly_31st_goes_30apr_then_31may`
  - `monthly_31st_feb_non_leap_is_28th`
  - `yearly_feb29_anchor_is_feb28_in_2027`
  - `skips_missed_occurrences` (daily due three days ago returns tomorrow 09:00 when now is 10:00)
  - `none_returns_null`
  - `gap_time_moves_forward`
  - `overlap_takes_earlier`
  - `nextBirthday_today_counts`
  - `nextBirthday_feb29`
- [ ] **Step 2: Run** `./gradlew :app:testDebugUnitTest --tests '*OccurrencesTest*'`. Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** it again. Expected: PASS.
- [ ] **Step 5: Commit** `feat(android): repeat and birthday occurrence maths`

### Task 6: Android — schedule planner and alarms

**Files:**
- Create: `reminders/SchedulePlanner.kt`, `reminders/ReminderScheduler.kt`, `reminders/RescheduleReceiver.kt`
- Modify: `AndroidManifest.xml` (`USE_EXACT_ALARM`, `SCHEDULE_EXACT_ALARM`, `RECEIVE_BOOT_COMPLETED`, `POST_NOTIFICATIONS`; the receiver for `BOOT_COMPLETED`, `MY_PACKAGE_REPLACED`, `TIME_SET` and `TIMEZONE_CHANGED`), `AlfredApp.kt` (start the scheduler's observer), `di/` (provide the scheduler)
- Test: `reminders/SchedulePlannerTest.kt`

**Interfaces:**
- Consumes: Tasks 4 and 5
- Produces:
  - `sealed interface Planned { val key: String; val at: Instant }`, with two cases:
    - `Planned.Reminder(key, at, reminderId)`
    - `Planned.Birthday(key, at, personId, date: LocalDate, kind: BirthdayKind)`, where `enum BirthdayKind { HeadsUp, Day }`
  - `data class Plan(val future: List<Planned>, val dueNow: List<Planned>)`
  - `object SchedulePlanner { fun plan(reminders: List<ReminderEntity>, people: List<PersonEntity>, notified: Set<String>, birthdaySnoozes: Map<String, Instant>, now: Instant, headsUpDays: Int): Plan }`:
    - A reminder whose fire time is `<= now` and whose key isn't in `notified` goes in `dueNow`.
    - A birthday that is due now goes in `dueNow` only if its date is today.
    - A birthday snooze replaces that key's time.
  - `class ReminderScheduler`:
    - `suspend fun rescheduleAll()` loads everything, plans, sets alarms for `future` with `setExactAndAllowWhileIdle`, and falls back to `setAndAllowWhileIdle` when `!canScheduleExactAlarms()`. It cancels alarms for keys planned last time but not now; the planned keys are kept in a small SharedPreferences set. It hands `dueNow` to `ReminderNotifier.show` (Task 7).
    - `rescheduleAll` is also called by a collector on `ReminderRepository.live` combined with the people and gift Flows (debounced 500 ms), after every sync, and by `RescheduleReceiver`.
    - The request code is `key.hashCode()`, and the PendingIntent extra is the key.
    - (Task 7 adds the fire receiver; until then the alarm intent targets `ReminderAlarmReceiver`, declared here as an empty class.)

- [ ] **Step 1: Write failing tests** in `SchedulePlannerTest`:
  - `oneOff_future_isPlannedAtDueAt`
  - `snoozed_firesAtEarlierOfSnoozeAndDue`
  - `done_and_tombstoned_notPlanned` (Review Focus 2)
  - `overdue_notNotified_isDueNow_once` (with the key in `notified` it isn't)
  - `threeDaysOff_daily_givesSingleDueNow` (Review Focus 3)
  - `birthday_headsUp_and_day_at_9am_london`
  - `headsUp_zero_disables`
  - `headsUp_passed_but_birthday_not_skipsHeadsUp`
  - `birthday_missed_yesterday_notShown`
  - `feb29_person_in_2027_on_feb28`
  - `birthdaySnooze_replacesTime`
  - `deletedPerson_noBirthday`
- [ ] **Step 2: Run** `./gradlew :app:testDebugUnitTest --tests '*SchedulePlannerTest*'`. Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** the full Android suite. Expected: PASS.
- [ ] **Step 5: Commit** `feat(android): plan and schedule reminder and birthday alarms (DEV-123)`

### Task 7: Android — notifications, firing, Done and Snooze

**Files:**
- Create: `reminders/ReminderNotifier.kt`, `reminders/ReminderAlarmReceiver.kt` (fill in the Task 6 stub), `reminders/ReminderActionReceiver.kt`, `reminders/FireHandler.kt` (the logic, testable without Android)
- Modify: `AndroidManifest.xml` (the action receiver), `AlfredApp.kt` (create both channels at start-up)
- Test: `reminders/FireHandlerTest.kt`

**Interfaces:**
- Consumes: Tasks 4–6
- Produces:
  - `class FireHandler(repo, people: PeopleRepository, notifier: Notifier, clock: () -> Instant, headsUpDays: suspend () -> Int)`, where `interface Notifier { fun showReminder(r: ReminderEntity, person: PersonEntity?); fun showBirthday(p: PersonEntity, date: LocalDate, kind: BirthdayKind, gifts: List<GiftIdeaEntity>); fun cancel(key: String) }`. Methods:
    - `suspend fun onFire(key: String)` re-reads the cache:
      - If the reminder is missing, tombstoned or done, or its current fire key differs from `key`, it does nothing.
      - If the key is already notified, it does nothing.
      - Otherwise it shows the notification and marks the key notified.
      - For a repeating reminder it then calls `advance` to the next occurrence; for any reminder it clears `snoozed_until` if that was what fired.
      - For a birthday it re-checks that the person is live and that the planned date still matches their birthday, then shows it with up to 3 unbought gift ideas and clears that key's birthday snooze.
    - `suspend fun onDone(key: String)` calls `markDone` for a one-off reminder and does nothing for repeating ones; both cases cancel the notification.
    - `suspend fun onSnooze(key: String)` sets the reminder's `snoozed_until`, or the birthday snooze, to now + 60 minutes and cancels the notification.
  - `ReminderNotifier` implements `Notifier`:
    - Reminder: title = text; body = `spoken`-style time (e.g. `Today 16:00`) plus `· Kate` when a person is linked; actions **Done** and **Snooze 1 hour**; tap opens `MainActivity` on the Reminders tab.
    - Heads-up: `Kate's birthday is on Saturday 14 March (turning 40)`, with gift ideas in `BigTextStyle` as `Gift ideas: book, scarf, mug`.
    - On the day: `It's Kate's birthday today.`
    - Birthday action: **Snooze 1 hour**.
  - After every `FireHandler` call, `ReminderScheduler.rescheduleAll()` runs. The receivers use `goAsync()`.

- [ ] **Step 1: Write failing tests** in `FireHandlerTest`, with fakes:
  - `fire_oneOff_showsAndMarksNotified`
  - `fire_twice_showsOnce`
  - `fire_repeating_advancesToNextFuture`
  - `fire_afterTombstone_showsNothing` (Review Focus 2)
  - `fire_staleKeyAfterReschedule_showsNothing`
  - `fire_birthday_deletedPerson_showsNothing` (Review Focus 4)
  - `fire_birthday_changedDate_showsNothing` (Review Focus 4)
  - `fire_headsUp_passesThreeUnboughtGifts`
  - `done_oneOff_setsDone`
  - `done_repeating_onlyCancels`
  - `done_onDeleted_noCrash` (Review Focus 5)
  - `snooze_reminder_sixtyMinutes`
  - `snooze_birthday_isLocal`
- [ ] **Step 2: Run** `./gradlew :app:testDebugUnitTest --tests '*FireHandlerTest*'`. Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** the full Android suite, then `./gradlew :app:assembleDebug`. Expected: PASS and BUILD SUCCESSFUL.
- [ ] **Step 5: Commit** `feat(android): reminder and birthday notifications with Done and Snooze (DEV-123, DEV-124)`

### Task 8: Android — prompt sync, periodic sync and strict-tool order

**Files:**
- Modify:
  - `remote/McpToolSource.kt`: when a `callTool` for `add_reminder`, `cancel_reminder` or `snooze_reminder` returns without an error, it calls an injected `onReminderToolUsed: () -> Unit`, which is wired to `ListsRepository.requestSync()` on the application scope.
  - `lists/SyncWorker.kt`: `schedulePeriodicSync(context)` (30 minutes, network constraint, unique `alfred-periodic-sync`, KEEP), called from `AlfredApp.onCreate`.
  - `lists/SyncEngine.kt`: after a successful sync it calls `ReminderScheduler.rescheduleAll()` through an injected callback.
  - `llm/claude/ClaudeMapping.kt`: `strictToolNames` drops read-only tools first, meaning names starting `list_`, `recall_`, `find_` or `upcoming_`, then those with the most optional parameters.
  - `android/app/src/test/resources/m3_server_tools_list.json`: replace it with `m4_server_tools_list.json`, the server's real `tools/list` output after Task 3.
- Test: `remote/McpToolSourceTest.kt`, `llm/claude/ClaudeStrictLimitsTest.kt`

**Interfaces:**
- Consumes: Task 3's tool names, Task 6's `ReminderScheduler`

- [ ] **Step 1: Write failing tests**
  - `McpToolSourceTest`:
    - `addReminder_success_triggersSync`
    - `addReminder_error_doesNotTriggerSync`
    - `otherTool_doesNotTriggerReminderSync`
  - `ClaudeStrictLimitsTest`:
    - `m4Tools_withinLimits`
    - `addReminder_staysStrict`
    - `readOnlyToolsLoseStrictFirst`
- [ ] **Step 2: Run** those tests. Expected: FAIL.
- [ ] **Step 3: Implement.** Generate the fixture by running the server and calling `tools/list` (as the M3 fixture was made).
- [ ] **Step 4: Run** the full Android suite. Expected: PASS.
- [ ] **Step 5: Commit** `feat(android): sync after reminder tools, periodic sync, strict tools favour writes`

### Task 9: Android — Reminders tab, heads-up setting, setup checklist, README

**Files:**
- Create: `ui/reminders/RemindersScreen.kt`, `ui/reminders/RemindersViewModel.kt`
- Modify:
  - `MainActivity.kt`: `TABS` gains `Tab("reminders", "Reminders")`; handle the notification's open-Reminders intent extra.
  - `data/SettingsRepository.kt`: `birthdayHeadsUpDays: Int` (key `birthday_heads_up_days`, default 7, clamped 0–30) and `setBirthdayHeadsUpDays`.
  - `ui/settings/SettingsScreen.kt` and `SettingsViewModel.kt`: a "Birthday heads-up" control (0 shows "Off").
  - `ui/home/SetupStatus.kt`: `notificationsGranted` and `exactAlarmsAllowed`, both in `complete`, plus the checklist rows.
  - `ui/home/HomeScreen.kt`: request `POST_NOTIFICATIONS` the first time, as for the mic.
  - `android/README.md`: an M4 setup note (restart the server; grant notifications) and the device checklist from the spec's Testing section.
- Test: `ui/reminders/RemindersViewModelTest.kt`, `data/SettingsRepositoryTest.kt`, `ui/home/SetupStatusTest.kt`

**Interfaces:**
- Consumes: `ReminderRepository` (Task 4), `ReminderScheduler` (the setting change triggers `rescheduleAll`)
- Produces:
  - `RemindersViewModel.rows: StateFlow<List<ReminderRow>>`, where `ReminderRow(id, text, whenLabel, repeatLabel?, overdue: Boolean)`. Overdue rows come first; `whenLabel` looks like `Tomorrow 16:00`, `Today 09:00` or `Sat 14 Mar 09:00`. Empty state: `No reminders. Ask Alfred to remind you of something.`
  - Tapping a row calls `markDone` (one-off) or skips to the next occurrence (repeating). Swiping calls `cancel`.

- [ ] **Step 1: Write failing tests**
  - `RemindersViewModelTest`:
    - `overdueFirst`
    - `labels`
    - `tapRepeating_advances`
    - `swipe_cancels`
  - `SettingsRepositoryTest.headsUpDays_defaultSevenClamped`
  - `SetupStatusTest.incompleteWithoutNotifications`
- [ ] **Step 2: Run** those tests. Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** the full Android suite and `./gradlew :app:assembleDebug`. Expected: PASS and BUILD SUCCESSFUL.
- [ ] **Step 5: Commit** `feat(android): reminders tab, birthday heads-up setting and M4 checklist`
