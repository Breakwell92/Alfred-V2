# Alfred V2 M1 (Android MVP) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** An Android app that Dan sets as his default digital assistant. Long-pressing the side key opens an overlay; he speaks, Claude replies aloud, and Claude can set alarms and read or create calendar events.

**Architecture:** One Compose app module in `android/`. A `VoiceInteractionSession` hosts the overlay and drives a `ConversationController` state machine. The controller connects `SpeechInput`/`SpeechOutput` to a `ToolLoop`. The `ToolLoop` talks to an `LlmProvider` (the Claude implementation uses the official Java SDK) and a `ToolRegistry` that merges `ToolSource`s. Only `llm/claude` sees SDK types.

**Tech Stack:** Kotlin, Jetpack Compose + Material 3, Hilt, Preferences DataStore, kotlinx.serialization.json, kotlinx.coroutines, `com.anthropic:anthropic-java` 3.x, JUnit4 + kotlinx-coroutines-test + Turbine. Gradle Kotlin DSL with a version catalog, JDK 21 toolchain.

**Spec:** `docs/superpowers/specs/2026-12-02-alfred-m1-android-design.md`

## Global Constraints

- App root `android/`, package `co.dbdigital.alfred`, single module `app`.
- `minSdk 29`. `compileSdk`/`targetSdk` 37 if `sdkmanager --list` offers `platforms;android-37`, otherwise 36.
- Gradle JDK toolchain 21. R8/minify off in debug and release.
- No Claude SDK type outside `co.dbdigital.alfred.llm.claude`.
- Defaults: model `claude-opus-5-5`, effort `low`, `max_tokens` 4096, tool loop cap 6 rounds, `FOLLOW_UP_WINDOW_MS = 6000`.
- Speech language `en-GB`. TTS voice is en-GB where available.
- Time zone: `ZoneId.systemDefault()` everywhere (tools and system prompt).
- Never listen while TTS is speaking. Every failure ends in a short spoken sentence.
- API key never in the repo. `.gitignore` covers `local.properties`, `build/`, `.gradle/`, `.idea/`, `*.jks`, `*.keystore`.
- UK English in every user-facing string and in the system prompt.
- Unit test command (from `android/`): `./gradlew :app:testDebugUnitTest`. Device install: `./gradlew :app:installDebug`.

## Review Focus

1. **No API key set:** the overlay says "I need an API key. Open the Alfred app to add one." and makes no network call (test in Task 7).
2. **Malformed tool input** (missing `hour`, `minute` = 75, unparseable date): the result goes back to Claude with `isError = true` and nothing crashes (tests in Tasks 9 and 10).
3. **Overlay dismissed mid-request:** the coroutine is cancelled, TTS stops, and nothing is spoken after close (test in Task 7).
4. **Claude ends a turn with no text** (only tool calls earlier, empty final text): Alfred says "Done." rather than nothing (test in Task 3).
5. **Speech recogniser missing or mic permission revoked:** the overlay shows and speaks the error, and doesn't hang in Listening (test in Task 7).

---

### Task 1: Toolchain and project scaffold (DEV-105)

**Files:**
- Create: `.gitignore` (repo root), `android/settings.gradle.kts`, `android/build.gradle.kts`, `android/gradle.properties`, `android/gradle/libs.versions.toml`, Gradle wrapper files, `android/app/build.gradle.kts`, `android/app/src/main/AndroidManifest.xml`
- Create: `android/app/src/main/java/co/dbdigital/alfred/AlfredApp.kt` (`@HiltAndroidApp`), `MainActivity.kt` (`@AndroidEntryPoint`, Compose `AlfredTheme` with plain Material 3)
- Create: an empty `package-info`-style placeholder (`.gitkeep`) in `assistant`, `speech`, `llm`, `tools`, `ui`, `data`, `di`
- Test: `android/app/src/test/java/co/dbdigital/alfred/SmokeTest.kt`

**Interfaces:**
- Produces: a buildable app with Hilt and kotlinx.serialization plugins applied, plus test dependencies (junit4, kotlinx-coroutines-test, turbine).

- [ ] **Step 1: Install the toolchain (Dan approved Homebrew)**

```bash
brew install openjdk@21
brew install --cask android-commandlinetools
yes | sdkmanager --licenses
sdkmanager --list | grep "platforms;android-3[67]"
sdkmanager "platform-tools" "platforms;android-37" "build-tools;37.0.0"   # fall back to 36 / 36.0.0 if 37 isn't listed
```
Expected: `adb version` and `sdkmanager --version` both print a version. Write `sdk.dir` into `android/local.properties` (not committed).

- [ ] **Step 2: Initial commit and branch**

```bash
git add docs && git commit -m "docs: M1 Android design and plan"
git checkout -b m1-android
```

- [ ] **Step 3: Write `SmokeTest.smokeTestRuns()` asserting `1 + 1 == 2`**, then create the Gradle project (wrapper from the Homebrew `gradle` or a downloaded distribution, latest stable AGP/Kotlin/Compose BOM/Hilt).

- [ ] **Step 4: Verify the build**

Run: `cd android && ./gradlew :app:assembleDebug :app:testDebugUnitTest`
Expected: BUILD SUCCESSFUL, 1 test passed.

- [ ] **Step 5: Install on the phone (if plugged in)**

Run: `adb devices` (expected: one `device` line), then `./gradlew :app:installDebug`. The app opens to a blank "Alfred" screen.

- [ ] **Step 6: Commit** — `feat(android): scaffold Alfred V2 app (DEV-105)`

---

### Task 2: Settings store with encrypted API key, and settings screen (DEV-105)

**Files:**
- Create: `data/KeyCipher.kt`, `data/KeystoreKeyCipher.kt`, `data/SettingsRepository.kt`, `di/DataModule.kt`, `ui/settings/SettingsScreen.kt`, `ui/settings/SettingsViewModel.kt`
- Test: `test/.../data/SettingsRepositoryTest.kt`

**Interfaces:**
- Produces:
  - `interface KeyCipher { fun encrypt(plain: String): String; fun decrypt(cipher: String): String }`. `KeystoreKeyCipher` uses AES/GCM/NoPadding with alias `alfred_api_key`, output Base64(iv + ciphertext).
  - `data class AlfredSettings(val apiKey: String?, val model: String, val effort: Effort, val defaultCalendarId: Long?)`
  - `enum class Effort { LOW, MEDIUM, HIGH }` (wire value is the lowercase name)
  - `class SettingsRepository(dataStore: DataStore<Preferences>, cipher: KeyCipher)` with `val settings: Flow<AlfredSettings>`, `suspend fun current(): AlfredSettings`, `suspend fun setApiKey(key: String?)`, `setModel(String)`, `setEffort(Effort)`, `setDefaultCalendarId(Long?)`.

- [ ] **Step 1: Write failing tests** using a file-backed `PreferenceDataStoreFactory` in a temp folder and a `FakeKeyCipher` (reverses the string):
  - `defaultsWhenEmpty`: `current()` == `AlfredSettings(null, "claude-opus-5-5", Effort.LOW, null)`
  - `apiKeyStoredEncrypted`: after `setApiKey("sk-test")`, the raw preference value != `"sk-test"` and `current().apiKey == "sk-test"`
  - `blankApiKeyClears`: `setApiKey("  ")` makes `current().apiKey == null`
- [ ] **Step 2: Run** `./gradlew :app:testDebugUnitTest --tests '*SettingsRepositoryTest'`. Expected: FAIL (unresolved).
- [ ] **Step 3: Implement** the repository, `KeystoreKeyCipher`, and Hilt `DataModule` (singletons). Settings screen fields: masked API key with show/hide, model text field, effort segmented buttons. The calendar picker is added in Task 10. Add navigation from `MainActivity` (Home placeholder → Settings).
- [ ] **Step 4: Run tests.** Expected: PASS.
- [ ] **Step 5: On device**, enter a key, kill the app, reopen, and check the key is still set (masked).
- [ ] **Step 6: Commit** — `feat(android): settings with encrypted API key (DEV-105)`

---

### Task 3: Alfred LLM types, provider interface, fake provider (DEV-108)

**Files:**
- Create: `llm/LlmTypes.kt`, `llm/LlmProvider.kt`, `llm/LlmError.kt`, `llm/SystemPrompt.kt`
- Create (test fixtures): `test/.../llm/FakeLlmProvider.kt`
- Test: `test/.../llm/SystemPromptTest.kt`, `test/.../llm/LlmReplyTest.kt`

**Interfaces:**
- Produces:
```kotlin
enum class Role { USER, ASSISTANT }
sealed interface Part {
  data class Text(val text: String) : Part
  data class ToolCall(val id: String, val name: String, val input: JsonObject) : Part
  data class ToolResultPart(val callId: String, val content: String, val isError: Boolean) : Part
}
data class Message(val role: Role, val parts: List<Part>, val providerPayload: Any? = null)
data class LlmTool(val name: String, val description: String, val inputSchema: JsonObject)
data class Conversation(val system: String, val dynamicSystem: String, val messages: List<Message>, val tools: List<LlmTool>)
enum class StopReason { END_TURN, TOOL_USE, MAX_TOKENS, REFUSAL, OTHER }
data class LlmReply(val message: Message, val stopReason: StopReason) {
  val toolCalls: List<Part.ToolCall>
  val text: String   // joined Text parts, trimmed; "Done." if empty and stopReason == END_TURN
}
interface LlmProvider { suspend fun complete(conversation: Conversation): LlmReply }   // throws LlmError
sealed class LlmError(val spoken: String) : Exception(spoken) {
  object MissingApiKey; object Network; object Auth; object RateLimited; object Overloaded; object Refused; data class Unknown(val detail: String)
}
object SystemPrompt { val STATIC: String; fun dynamic(now: ZonedDateTime): String }
```
- `LlmError.spoken` text: MissingApiKey "I need an API key. Open the Alfred app to add one." · Network "I can't reach Claude right now." · Auth "My API key isn't working. Check it in the Alfred app." · RateLimited "I'm being rate limited. Try again in a moment." · Overloaded "Claude is busy right now. Try again shortly." · Refused "I can't help with that one." · Unknown "Something went wrong talking to Claude."

- [ ] **Step 1: Write failing tests:**
  - `LlmReplyTest.emptyEndTurnSaysDone`: a reply with no Text parts at END_TURN → `text == "Done."`
  - `LlmReplyTest.toolCallsExtracted`: two ToolCall parts → `toolCalls.size == 2`
  - `SystemPromptTest.dynamicIncludesDateTimeAndZone`: `dynamic(ZonedDateTime.of(2026,3,29,9,5,0,0, ZoneId.of("Europe/London")))` contains `"Sunday 29 March 2026"`, `"09:05"` and `"Europe/London"`
  - `SystemPromptTest.staticHasNoTimestamp`: `STATIC` contains no digit sequence matching `\d{2}:\d{2}` (keeps it cache-stable)
- [ ] **Step 2: Run.** Expected: FAIL.
- [ ] **Step 3: Implement.** The `STATIC` prompt covers: Alfred, a concise, courteous British butler-style voice assistant to Dan; replies are one to three short spoken sentences, with no markdown, lists, emoji or URLs; use tools when they help, then say plainly what was done; never claim to have done something a tool didn't confirm; Alfred can't read, change or cancel existing alarms; ask a short question if a request is ambiguous. `FakeLlmProvider` takes a queue of `LlmReply` and records every `Conversation` it received.
- [ ] **Step 4: Run.** Expected: PASS.
- [ ] **Step 5: Commit** — `feat(android): LLM provider interface and types (DEV-108)`

---

### Task 4: Tool layer and tool loop (DEV-109)

**Files:**
- Create: `tools/ToolTypes.kt`, `tools/ToolSource.kt`, `tools/LocalTool.kt`, `tools/LocalToolSource.kt`, `tools/ToolRegistry.kt`, `tools/ToolLoop.kt`, `tools/ConfirmationHandler.kt`, `tools/PushHook.kt`, `tools/local/time/GetCurrentTimeTool.kt`, `di/ToolsModule.kt`
- Test: `test/.../tools/ToolRegistryTest.kt`, `test/.../tools/ToolLoopTest.kt`, `test/.../tools/GetCurrentTimeToolTest.kt`

**Interfaces:**
- Consumes: Task 3 types.
- Produces:
```kotlin
data class ToolDefinition(val name: String, val description: String, val inputSchema: JsonObject, val requiresConfirmation: Boolean = false)
data class ToolResult(val content: List<String>, val isError: Boolean = false)   // mirrors MCP CallToolResult (text parts only)
interface ToolSource { val id: String; suspend fun listTools(): List<ToolDefinition>; suspend fun callTool(name: String, args: JsonObject): ToolResult }
interface LocalTool { val definition: ToolDefinition; suspend fun call(args: JsonObject): ToolResult }
class LocalToolSource @Inject constructor(tools: Set<@JvmSuppressWildcards LocalTool>) : ToolSource   // id = "local"
class ToolRegistry(sources: List<ToolSource>) { suspend fun tools(): List<ToolDefinition>; suspend fun call(name: String, args: JsonObject): ToolResult }
fun interface ConfirmationHandler { suspend fun confirm(tool: ToolDefinition, args: JsonObject): Boolean }   // M1 binding: always true
interface PushHook   // empty stub for M4
class ToolLoop(provider: LlmProvider, registry: ToolRegistry, confirm: ConfirmationHandler, maxRounds: Int = 6) {
  suspend fun run(history: List<Message>, system: String, dynamicSystem: String): ToolLoopOutcome
}
data class ToolLoopOutcome(val history: List<Message>, val replyText: String)
class GetCurrentTimeTool(clock: Clock) : LocalTool   // name "get_current_time"
```
- Rules: on a name clash, the first source wins and a warning is logged (`Alfred/Tools`). An unknown tool → `ToolResult(["Unknown tool: X"], isError=true)`. A thrown exception → `ToolResult([message], isError=true)`. A declined confirmation → `ToolResult(["Dan declined"], isError=true)`. All tool calls in one reply run concurrently (`coroutineScope { map { async } }`), and their results go back in **one** USER message in call order. When `maxRounds` is reached, `replyText = "Sorry, I couldn't finish that."`. `MAX_TOKENS`/`REFUSAL`/`OTHER` end the loop with the reply's text (or "Done.").

- [ ] **Step 1: Write failing tests** (FakeLlmProvider plus fake LocalTools):
  - `ToolRegistryTest.firstSourceWinsOnClash`, `ToolRegistryTest.unknownToolIsErrorResult`
  - `ToolLoopTest.plainAnswerOneRound`: one END_TURN reply → `replyText == "Hello Dan."`, history has user + assistant
  - `ToolLoopTest.toolRoundThenAnswer`: reply 1 has ToolCall(get_current_time), reply 2 is END_TURN → the provider saw 2 conversations, and the second ends with a USER message holding one ToolResultPart with the matching `callId`
  - `ToolLoopTest.parallelCallsOneResultMessage`: two ToolCalls → exactly one USER message with 2 ToolResultParts in call order
  - `ToolLoopTest.toolExceptionBecomesErrorResult`: the tool throws `IllegalArgumentException("bad hour")` → a ToolResultPart with `isError=true` and content "bad hour", and the loop continues
  - `ToolLoopTest.stopsAfterMaxRounds`: the provider always returns tool calls → 6 provider calls, `replyText == "Sorry, I couldn't finish that."`
  - `ToolLoopTest.assistantPayloadPreserved`: an assistant Message with `providerPayload = "X"` from reply 1 appears unchanged in the conversation for round 2
  - `GetCurrentTimeToolTest.returnsZoneAndTime` with a fixed `Clock`
- [ ] **Step 2: Run.** Expected: FAIL.
- [ ] **Step 3: Implement.** `ToolsModule` binds `GetCurrentTimeTool` `@IntoSet`, provides `ToolRegistry(listOf(localToolSource))`, an always-approve `ConfirmationHandler`, and `Clock.systemDefaultZone()`.
- [ ] **Step 4: Run.** Expected: PASS.
- [ ] **Step 5: Commit** — `feat(android): MCP-shaped tool layer and tool loop (DEV-109)`

---

### Task 5: Claude provider (DEV-108)

**Files:**
- Create: `llm/claude/ClaudeProvider.kt`, `llm/claude/ClaudeMapping.kt`, `llm/claude/ClaudeErrors.kt`, `di/LlmModule.kt`
- Test: `test/.../llm/claude/ClaudeMappingTest.kt`, `test/.../llm/claude/ClaudeErrorsTest.kt`

**Interfaces:**
- Consumes: `LlmProvider`, Task 3 types, `SettingsRepository.current()`.
- Produces: `class ClaudeProvider @Inject constructor(settings: SettingsRepository) : LlmProvider`. `ClaudeMapping` holds pure functions: `fun buildParams(conv: Conversation, model: String, effort: Effort): MessageCreateParams` and `fun toReply(msg: com.anthropic.models.messages.Message): LlmReply`. `fun mapError(t: Throwable): LlmError`.
- Rules: system is sent as two text blocks, `STATIC` with `cache_control` ephemeral followed by `dynamicSystem`. Tools use `strict: true` and `additionalProperties: false`. `tool_choice` is omitted (auto). There's no `thinking` param (adaptive by default), `output_config.effort` comes from settings, and `max_tokens` is 4096. An assistant message whose `providerPayload` is a `List<ContentBlock>` is replayed with those blocks unchanged (`toParam()`). Other assistant messages map from parts. In `toReply`, `providerPayload = msg.content()`. Refusal fallback: add beta `server-side-fallback-2026-07-01` with `fallbacks: "default"` through the SDK's additional-body/headers if the builder doesn't expose them; if the request is rejected, remove it and leave a code comment. The client (`AnthropicOkHttpClient.builder().apiKey(key).build()`) is cached per key and rebuilt when the key changes. Calls run on `Dispatchers.IO`. A missing key throws `LlmError.MissingApiKey` before any network call.
- Error map: `UnauthorizedException`/`PermissionDeniedException` → Auth · `RateLimitException` → RateLimited · status 529 / `InternalServerException` → Overloaded · `AnthropicIoException` / `IOException` → Network · stop reason `refusal` → Refused · anything else → Unknown.

- [ ] **Step 1: Write failing tests:**
  - `buildParamsMapsToolsAndRoles`: a conversation with 1 tool and user→assistant(ToolCall)→user(ToolResultPart) → params have 3 messages, tool name/schema preserved, the tool_result `tool_use_id` matches, and `is_error` is carried
  - `buildParamsReplaysPayloadVerbatim`: build a `Message` from a JSON fixture with a thinking block plus tool_use, run `toReply`, then `buildParams` → the assistant param contains the thinking block with the same signature
  - `buildParamsSystemHasStaticThenDynamic`: system has 2 blocks; the first has cache_control and the second equals `dynamicSystem`
  - `toReplyMapsStopReasons`: `end_turn`→END_TURN, `tool_use`→TOOL_USE, `refusal`→REFUSAL
  - `ClaudeErrorsTest`: each exception class → the expected `LlmError` subtype
  - `missingKeyThrowsBeforeNetwork`: settings with a null key → `complete()` throws `MissingApiKey`
- [ ] **Step 2: Run.** Expected: FAIL.
- [ ] **Step 3: Implement.** Work out exact SDK builder names with `jar tf`/`javap` against the resolved `anthropic-java` jar. Don't guess: let the compiler correct you. Convert `JsonObject` to SDK `JsonValue` by parsing the JSON string.
- [ ] **Step 4: Run.** Expected: PASS.
- [ ] **Step 5: Live smoke check** (needs Dan's key in the env, nothing committed): a debug-only `ClaudeSmokeTest` that's `@Ignore`d unless `ALFRED_LIVE_KEY` is set. It asks "What's the time?" with `get_current_time` registered, through `ToolLoop`. Expected: a one-sentence spoken-style answer containing the current hour.
- [ ] **Step 6: Commit** — `feat(android): Claude provider via official SDK (DEV-108)`

---

### Task 6: Default assistant registration and overlay shell (DEV-106)

**Files:**
- Create: `assistant/AlfredVoiceInteractionService.kt`, `assistant/AlfredSessionService.kt` (`@AndroidEntryPoint`), `assistant/AlfredSession.kt`, `assistant/AlfredRecognitionService.kt` (stub), `assistant/overlay/OverlayContent.kt`, `assistant/overlay/OverlayState.kt`, `assistant/ActivityStarter.kt`, `res/xml/interaction_service.xml`
- Modify: `AndroidManifest.xml`

**Interfaces:**
- Produces:
  - `sealed interface OverlayState { object Idle; data class Listening(val partial: String); object Thinking; data class Speaking(val text: String); data class Error(val message: String); object Done }`
  - `data class OverlayUi(val state: OverlayState, val transcript: List<Pair<Role, String>>)`
  - `interface ActivityStarter { fun start(intent: Intent): Boolean }`. `SessionActivityStarter` is a Hilt singleton holder that the session sets in `onShow` and clears in `onHide`. It calls `session.startAssistantActivity(intent)` and returns false when there's no active session.
  - `AlfredSession(context, controllerFactory)` is a `LifecycleOwner`, `ViewModelStoreOwner` and `SavedStateRegistryOwner`. `onCreateContentView()` returns a `ComposeView` showing `OverlayContent(ui, onTapCard, onDismiss)`.
- Manifest: the service has `android.permission.BIND_VOICE_INTERACTION`, an intent-filter for `android.service.voice.VoiceInteractionService`, and meta-data `android.voice_interaction` → `@xml/interaction_service`. The session service and recognition service (`android.speech.RecognitionService` filter + `android.speech` meta) are declared too. Permissions: `RECORD_AUDIO`, `READ_CALENDAR`, `WRITE_CALENDAR`, `com.android.alarm.permission.SET_ALARM`, `INTERNET`.

- [ ] **Step 1: Implement** the service, session, stub recogniser and overlay. The overlay is a bottom card on a translucent scrim: a state line ("Listening…", "Thinking…"), then the transcript. A tap on the scrim or a downward swipe calls `hide()`. For this task the overlay shows the placeholder "Alfred is here."
- [ ] **Step 2: Build and install.** `./gradlew :app:installDebug`. Expected: BUILD SUCCESSFUL.
- [ ] **Step 3: Device check (hand-off to Dan):** Settings → Apps → Choose default apps → Digital assistant app lists **Alfred**. Select it. Settings → Advanced features → Side button → Press and hold → Digital assistant. Long-press the side key from the home screen and from another app, and the overlay appears. Tapping outside closes it. Also try with the phone locked and record what happens in `android/README.md` (created in Task 11; until then, note it in the commit message).
- [ ] **Step 4: Commit** — `feat(android): register as default assistant with overlay (DEV-106)`

---

### Task 7: Speech in/out and the conversation controller (DEV-107, DEV-110)

**Files:**
- Create: `speech/SpeechInput.kt`, `speech/SpeechOutput.kt`, `speech/AndroidSpeechInput.kt`, `speech/AndroidSpeechOutput.kt`, `assistant/ConversationController.kt`, `di/SpeechModule.kt`
- Modify: `assistant/AlfredSession.kt` (uses the controller), `assistant/overlay/OverlayContent.kt` (renders states and transcript, tap behaviour)
- Test: `test/.../assistant/ConversationControllerTest.kt` (fake speech + FakeLlmProvider + ToolLoop)

**Interfaces:**
- Consumes: `ToolLoop`, `SystemPrompt`, `LlmError`, `OverlayUi`, `SettingsRepository`.
- Produces:
```kotlin
sealed interface SpeechEvent { data class Partial(val text: String); data class Final(val text: String); data class Error(val kind: SpeechErrorKind) }
enum class SpeechErrorKind { NO_MATCH, NETWORK, PERMISSION_DENIED, BUSY, UNAVAILABLE, OTHER }
interface SpeechInput { fun listen(): Flow<SpeechEvent>; fun stop() }   // flow completes after Final or Error
interface SpeechOutput { suspend fun speak(text: String); fun stop() }   // speak returns when the utterance ends or stop() is called
class ConversationController(input: SpeechInput, output: SpeechOutput, loop: ToolLoop, clock: Clock, scope: CoroutineScope, followUpWindowMs: Long = 6000) {
  val ui: StateFlow<OverlayUi>
  fun start(); fun onCardTapped(); fun cancel()
  val closeRequests: Flow<Unit>
}
```
- Behaviour: `start()` → Listening. A Final with non-blank text → append a USER message → Thinking → `loop.run` → Speaking(reply) → `output.speak` → FollowUp listening with a `withTimeoutOrNull(followUpWindowMs)` on the first Partial/Final → if nothing is heard, Done + close. NO_MATCH on the first listen → speak "I didn't catch that." then Done. NO_MATCH in follow-up → Done silently. Other speech errors → Error with spoken text: PERMISSION_DENIED "I need microphone permission. Open the Alfred app to allow it." · NETWORK "I can't hear you without a connection." · UNAVAILABLE "Speech recognition isn't available on this phone." · other "Sorry, something went wrong listening." An `LlmError` → speak `error.spoken` → Done. `onCardTapped()` while Speaking → `output.stop()` and go straight to follow-up listening. While Listening it restarts listening. `cancel()` cancels the job and calls `input.stop()` and `output.stop()`. Listening never starts until `speak` returns.
- `AndroidSpeechInput`: `SpeechRecognizer.isRecognitionAvailable` false → emit Error(UNAVAILABLE). Intent with `LANGUAGE_MODEL_FREE_FORM`, `EXTRA_LANGUAGE "en-GB"`, `EXTRA_PARTIAL_RESULTS true`, and all calls on the main thread. `AndroidSpeechOutput`: a Hilt singleton with a single `TextToSpeech`, en-GB voice if `availableLanguages` allows, and `UtteranceProgressListener` resuming a `suspendCancellableCoroutine`.

- [ ] **Step 1: Write failing tests** (virtual time via `runTest`, fake input scripted per listen):
  - `happyPathSpeaksReplyThenClosesAfterSilence`: Final("what time is it") → the provider gets one conversation, output spoke "It's nine.", and after 6000 ms of no speech the state is Done and closeRequests emitted
  - `followUpKeepsHistory`: Final("q1"), reply, follow-up Final("q2") → the provider's second conversation contains q1, the reply, and q2
  - `neverListensWhileSpeaking`: the fake output suspends; assert `input.listen()` isn't called until speak resumes
  - `tapDuringSpeechStopsAndListens`: `onCardTapped()` during Speaking → `output.stopCalls == 1` and the state becomes Listening
  - `missingApiKeySpeaksAndCloses`: the provider throws `LlmError.MissingApiKey` → spoken text equals its `spoken`, state Done
  - `cancelMidRequestSpeaksNothing`: the provider suspends; `cancel()` → afterwards `output.spoken` is empty and `input.stopCalls >= 1`
  - `permissionDeniedShowsError`: the first listen emits Error(PERMISSION_DENIED) → state is Error with the permission message, and the message is spoken
  - `unavailableRecogniserDoesNotHang`: Error(UNAVAILABLE) → state ends at Done
- [ ] **Step 2: Run.** Expected: FAIL.
- [ ] **Step 3: Implement** the controller and Android speech classes. Wire up the session: `onShow` creates the controller with a scope tied to the session and calls `start()`; `onHide` calls `cancel()`; `closeRequests` → `hide()`. Starting a new session always starts a fresh history.
- [ ] **Step 4: Run.** Expected: PASS.
- [ ] **Step 5: Device check (Dan):** long-press side key, ask "What time is it?" → partial text shows live → Alfred answers aloud in a UK voice → ask "And what day is it?" within 6 s → it answers in context → silence closes the overlay. Tapping while it speaks cuts it off. Without mic permission (revoke it in system settings) → the overlay says the permission message.
- [ ] **Step 6: Commit** — `feat(android): speech and conversation flow in overlay (DEV-107, DEV-110)`

---

### Task 8: Home screen setup checklist and permissions (DEV-105, DEV-106)

**Files:**
- Create: `ui/home/HomeScreen.kt`, `ui/home/SetupStatus.kt`
- Modify: `MainActivity.kt`

**Interfaces:**
- Produces: `data class SetupStatus(val micGranted: Boolean, val calendarGranted: Boolean, val apiKeySet: Boolean, val isDefaultAssistant: Boolean?)`, where `null` means unknown. `fun readIsDefaultAssistant(context): Boolean?` reads `Settings.Secure.getString(cr, "voice_interaction_service")` and compares its component package with ours, returning null if that throws or the value is null.

- [ ] **Step 1: Implement** the checklist rows, each with a ✓ or an action button: request mic / request calendar (runtime permissions), "Add API key" → Settings, "Set as digital assistant" → `Intent("android.settings.MANAGE_DEFAULT_APPS_SETTINGS")`, falling back to `Settings.ACTION_VOICE_INPUT_SETTINGS`, then to `Settings.ACTION_SETTINGS`. Show a static text card with the Samsung side-key path: "Settings → Advanced features → Side button → Press and hold → Digital assistant". Refresh the status on resume.
- [ ] **Step 2: Build, install, and check on the device** that each button opens the right place and each row ticks after the action.
- [ ] **Step 3: Commit** — `feat(android): home setup checklist (DEV-105, DEV-106)`

---

### Task 9: Alarm tools (DEV-111)

**Files:**
- Create: `tools/local/alarm/AlarmArgs.kt`, `tools/local/alarm/SetAlarmTool.kt`, `tools/local/alarm/ShowAlarmsTool.kt`, `tools/local/alarm/AlarmIntents.kt`
- Modify: `di/ToolsModule.kt` (bind both `@IntoSet`)
- Test: `test/.../tools/local/alarm/AlarmArgsTest.kt`, `test/.../tools/local/alarm/SetAlarmToolTest.kt`

**Interfaces:**
- Consumes: `LocalTool`, `ActivityStarter`.
- Produces: `data class AlarmRequest(val hour: Int, val minute: Int, val label: String?, val days: List<DayOfWeek>)`. `fun parseAlarmArgs(args: JsonObject): Result<AlarmRequest>`. `fun AlarmRequest.toIntent(): Intent` (`ACTION_SET_ALARM`, `EXTRA_HOUR`, `EXTRA_MINUTES`, `EXTRA_MESSAGE`, `EXTRA_DAYS` as `ArrayList<Int>` of `Calendar.MONDAY…`, `EXTRA_SKIP_UI true`). The tool calls `ActivityStarter.start(intent)`. If that returns false → error result "Couldn't open the clock app."
- Schemas: `set_alarm` {hour: integer 0–23, minute: integer 0–59, label?: string, days?: array of enum ["mon","tue","wed","thu","fri","sat","sun"]}, required [hour, minute]. Description ends: "This only creates alarms. Alfred cannot list, change or cancel existing alarms." `show_alarms` {} — "Opens the clock app's alarm list on screen." Success content: `"Alarm set for 06:30"` plus ` (gym)` / ` on Mon, Tue, …` as applicable.

- [ ] **Step 1: Write failing tests:**
  - `parsesHourMinute`: {hour:6, minute:30} → AlarmRequest(6,30,null,[])
  - `parsesDaysAndLabel`: days ["mon","fri"], label "gym" → [MONDAY, FRIDAY], "gym"
  - `rejectsMissingHour`, `rejectsMinute75`, `rejectsUnknownDay("someday")` → `isFailure`
  - `SetAlarmToolTest.invalidArgsReturnErrorResult`: {minute:75} → `ToolResult.isError == true`, and the fake starter is never called
  - `SetAlarmToolTest.starterFailureIsError`: the fake starter returns false → isError, content "Couldn't open the clock app."

  (Intent extras are checked on the device; `Intent` is a stub in JVM tests, so the tool takes a `(AlarmRequest) -> Intent` factory, faked in tests.)
- [ ] **Step 2: Run.** Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run.** Expected: PASS.
- [ ] **Step 5: Device check (Dan):** "Wake me up at 6:30" → an alarm at 06:30 appears in Samsung Clock with no extra taps, and Alfred confirms it. "Set an alarm for 7 on weekdays called gym" → a repeating Mon–Fri "gym" alarm. "Show my alarms" → Clock opens on alarms. "Cancel my 6:30 alarm" → Alfred says it can't.
- [ ] **Step 6: Commit** — `feat(android): alarm tools (DEV-111)`

---

### Task 10: Calendar tools and default calendar setting (DEV-112)

**Files:**
- Create: `tools/local/calendar/CalendarGateway.kt`, `tools/local/calendar/AndroidCalendarGateway.kt`, `tools/local/calendar/CalendarArgs.kt`, `tools/local/calendar/ListEventsTool.kt`, `tools/local/calendar/CreateEventTool.kt`
- Modify: `di/ToolsModule.kt`, `ui/settings/SettingsScreen.kt` (default calendar picker)
- Test: `test/.../tools/local/calendar/CalendarArgsTest.kt`, `ListEventsToolTest.kt`, `CreateEventToolTest.kt`

**Interfaces:**
- Consumes: `LocalTool`, `SettingsRepository`, `Clock`.
- Produces:
```kotlin
data class CalendarInfo(val id: Long, val name: String, val accountName: String, val accountType: String, val writable: Boolean)
data class EventInstance(val title: String, val start: ZonedDateTime, val end: ZonedDateTime, val location: String?, val allDay: Boolean)
data class NewEvent(val calendarId: Long, val title: String, val start: ZonedDateTime, val end: ZonedDateTime, val location: String?, val notes: String?)
interface CalendarGateway { suspend fun calendars(): List<CalendarInfo>; suspend fun instances(from: Instant, to: Instant): List<EventInstance>; suspend fun insert(e: NewEvent): Long }
fun parseLocalDateTime(s: String, zone: ZoneId): Result<ZonedDateTime>   // accepts "2026-12-04T13:00" and "2026-12-04T13:00:00"; rejects offsets/garbage
fun pickDefaultCalendar(cals: List<CalendarInfo>, settingId: Long?): CalendarInfo?   // setting if writable & present, else first writable with accountType "com.google", else first writable
```
- `AndroidCalendarGateway` queries `CalendarContract.Instances.CONTENT_URI` built with `appendId(from)` and `appendId(to)`, sorted by `BEGIN`. Inserts set `EVENT_TIMEZONE = zone.id`. A missing calendar permission throws `SecurityException`, which becomes the error result "I don't have calendar permission. Open the Alfred app to allow it."
- Schemas: `list_events` {start: string (local ISO date-time), end: string}, required both. `create_event` {title, start, end?, durationMinutes?: integer 1–1440, location?, notes?}, required [title, start]. Output is compact text, one line per event: `"Fri 4 Dec 13:00–14:00 Lunch with Sam @ Côte"`. All-day events are shown as `"Fri 4 Dec (all day) Title"`. No events → "No events." `create_event` success: `"Added Lunch with Sam, Fri 4 Dec 13:00–14:00"`.

- [ ] **Step 1: Write failing tests** (fake gateway, fixed Clock, zone Europe/London):
  - `parsesWithAndWithoutSeconds`, `rejectsGarbage`, `rejectsEndBeforeStart` (in `create_event`: end ≤ start → error result)
  - `defaultDurationIsSixtyMinutes`: start 2026-12-04T13:00 with no end → inserted end 14:00
  - `clockChangeHandled`: start 2026-03-29T00:30, durationMinutes 120 → stored end `2026-03-29T03:30+01:00` (London, DST starts 01:00), and the instant gap is 120 minutes
  - `pickDefaultCalendarPrefersSettingThenGoogle`: three cases
  - `listEventsFormatsCompactly`: two instances, one all-day → exact expected text
  - `listEventsPermissionErrorIsErrorResult`: the gateway throws SecurityException → isError with the permission message
  - `noWritableCalendarIsError`: → isError "I can't find a calendar I can add to."
- [ ] **Step 2: Run.** Expected: FAIL.
- [ ] **Step 3: Implement** the tools, the gateway, and the settings picker (lists writable calendars as "name (account)" and stores the id).
- [ ] **Step 4: Run.** Expected: PASS.
- [ ] **Step 5: Device check (Dan):** "What's on my calendar tomorrow?" → a short spoken summary. "Add lunch with Sam on Friday at 1" → a one-hour event shows in Google Calendar on the web, and Alfred reads it back.
- [ ] **Step 6: Commit** — `feat(android): calendar tools (DEV-112)`

---

### Task 11: README, acceptance checklist, final verification

**Files:**
- Create: `android/README.md`

- [ ] **Step 1: Write the README:** prerequisites (the Homebrew commands from Task 1), build/test/install commands, a "Setting Alfred as the assistant on Samsung" section, lock-screen findings from Task 6, and the M1 acceptance checklist. The checklist copies each acceptance criterion from DEV-105 to DEV-112 as a checkbox.
- [ ] **Step 2: Run the full suite.** `./gradlew :app:testDebugUnitTest :app:assembleDebug` → BUILD SUCCESSFUL, all tests pass.
- [ ] **Step 3: Dan runs the checklist on the phone.** Fix anything that fails in the task that owns it.
- [ ] **Step 4: Commit** — `docs(android): README and M1 acceptance checklist`
