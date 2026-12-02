# Alfred V2 — Milestone 1 (Android MVP) design

Date: 2026-12-02
Linear: project P-DEV-9, milestone "M1: MVP proof of concept", tickets DEV-105 to DEV-112.

## Intent

Dan wants to talk to Alfred without opening the app. He long-presses power (or uses the assistant gesture), Alfred's overlay appears over whatever is on screen, he speaks, Claude replies out loud, and Alfred carries out the request. M1 is a thin proof of concept so the core flow can be tried before building more.

The app itself is mostly a viewer for data Alfred creates later. In M1 it only holds settings and setup help.

## Changes from the Linear project

- **The backend will be Rust, not Laravel.** This affects M2 onwards (the data/MCP server). M1 has no server, so the only effect here is that the tool layer must not assume anything Laravel-specific. Tickets that mention Laravel get reworded separately.
- **Repo layout:** one repo. The Android app lives in `android/`, and the Rust server goes in `server/` later. (My call.)

## Source of truth
Where this doc and a Linear ticket disagree on *how* (Laravel vs. Rust, Hilt vs. Koin), this doc wins. Each ticket's **acceptance criteria** still apply and become the manual checklist in `android/README.md`. The tickets get updated to match this doc. (My call.)

## Goals (M1)

1. Alfred can be picked as the default digital assistant, and long-press power opens its overlay from any app (DEV-106).
2. Speech in uses `SpeechRecognizer` (en-GB, partial results). Speech out uses `TextToSpeech` (en-GB voice). Both sit behind `SpeechInput` / `SpeechOutput` interfaces (DEV-107).
3. Claude is reached through a provider interface that uses Alfred's own types (DEV-108).
4. An MCP-shaped tool layer: `ToolSource`, a registry, the tool loop, and a confirmation hook (DEV-109).
5. The conversation flow in the overlay: listening → thinking → speaking → follow-up window → close (DEV-110).
6. Tools: `set_alarm`, `show_alarms` (DEV-111), `list_events`, `create_event` (DEV-112), plus a `get_current_time` test tool.
7. App shell: a home screen with setup steps (permissions, default-assistant shortcut) and a settings screen (API key, model, default calendar) (DEV-105).

## Non-goals (M1)

- No MCP client, no server, no Room cache.
- No streaming responses.
- No wake word, on-device speech, cloud TTS, or Batman styling.
- No editing or deleting calendar events. No reading or cancelling alarms (Android has no API for this).
- No conversation storage beyond one overlay session.
- Not for the Play Store. Single user, Dan's phone only.

## Anti-goals

- Leaking Claude SDK types outside the `llm` package. That would defeat the swappable provider.
- Alfred hearing itself: never listen while TTS is speaking.
- Silent failures. Every error becomes a short spoken sentence.
- The API key ending up in the repo.

## Approaches considered

| Approach | Trade-off | Outcome |
|---|---|---|
| **Official Anthropic Java SDK + Hilt** | Typed, current API models, and SDK handles retries and errors. Pulls in Jackson (heavier APK, needs R8 care). Hilt needs an `@EntryPoint` to reach the voice session. | **Chosen by Dan.** |
| OkHttp + kotlinx.serialization + Koin | Small, Android-native. We maintain request/response types by hand. | Not chosen. |
| Manual DI, no library | Simplest, but the ticket asks for Hilt or Koin. | Dropped. |

## Decisions

### Platform and build
- Kotlin, Jetpack Compose, Material 3 (plain default theme), single `app` module.
- Target device: Dan's Samsung Galaxy on One UI 9.0 / Android 17 (API 37).
- `minSdk 29`. `targetSdk`/`compileSdk` is 37 if the platform is available in the SDK manager, otherwise 36.
- Gradle Kotlin DSL with a version catalog. The Gradle JDK toolchain is pinned to **JDK 21**: Java 25 is installed, but AGP doesn't reliably support it.
- R8/minify is **off** in both debug and release builds. This is personal use, and it avoids Jackson/SDK reflection problems. (My call.)
- `.gitignore` covers `local.properties`, build outputs, keystores and `.idea`.

### Package layout (`co.dbdigital.alfred` — my call, easy to change)
- `assistant`: `AlfredVoiceInteractionService`, `AlfredSessionService`, `AlfredSession`, overlay Compose UI, `ConversationController` (state machine).
- `speech`: `SpeechInput` / `SpeechOutput` interfaces, Android implementations.
- `llm`: `LlmProvider` interface and Alfred message/tool types, `ClaudeProvider`, the system prompt builder.
- `tools`: `ToolDefinition`, `ToolSource`, `ToolRegistry`, `ToolLoop`, `ConfirmationHandler`, `PushHook` stub. Subpackages `tools/local/{time,alarm,calendar}`.
- `ui`: home screen, settings screen, setup help.
- `data`: `SettingsRepository` (DataStore).
- `di`: Hilt modules.

### Dependency injection
- Hilt. `AlfredApp` is `@HiltAndroidApp`. `AlfredSessionService` is `@AndroidEntryPoint`. `AlfredSession` is created by the service and gets a `ConversationController` from it. The session is not a Hilt-injectable class, so it doesn't use field injection.
- Local tools are bound into a `Set<LocalTool>` using `@IntoSet` multibinding. Adding a tool means writing one class plus one `@Binds @IntoSet` line in a module.

### Settings and the API key
- Preferences DataStore stores the model name, effort, and default calendar ID.
- The API key is encrypted with an AES-GCM key held in the Android Keystore, and the ciphertext is stored in DataStore. It's a small helper class with no Tink and no deprecated `EncryptedSharedPreferences`. (My call.)
- Defaults: model `claude-opus-5-5`, effort `low` (fast spoken replies). Both can be changed in settings as free text or a dropdown.

### LLM provider (`llm`)
- Alfred-owned types: `Conversation(system, messages, tools)`, `Message` (role user/assistant), content parts `Text`, `ToolCall(id, name, inputJson)`, `ToolResult(callId, content, isError)`. The provider returns `LlmReply(parts, stopReason)`. `StopReason` is one of `EndTurn`, `ToolUse`, `MaxTokens`, `Refusal`, `Other`.
- **Opaque provider payload:** Opus 5.5 returns thinking blocks that must be sent back unchanged later in the same conversation. Each assistant `Message` therefore carries an optional `providerPayload: Any?`. `ClaudeProvider` stores the SDK's original content blocks there and replays them as they are. Other providers ignore it. This keeps SDK types out of the rest of the app while staying correct.
- `ClaudeProvider` uses `anthropic-java` (3.3.0 or the latest 3.x at build time) via `AnthropicOkHttpClient`. It makes non-streaming `client.messages().create(...)` calls on `Dispatchers.IO`, with `max_tokens` 4096. Thinking is left as the default (adaptive) and effort comes from settings. Server-side refusal fallbacks are turned on (`fallbacks: "default"`, beta `server-side-fallback-2026-07-01`). If that's awkward to send from the Java SDK, it's dropped and a refusal is handled as a spoken message.
- The client is rebuilt whenever the API key changes in settings.
- `tool_choice` stays `auto` (forced tool choice gives a 400 on Opus 5.5). Tools are sent with `strict: true`.
- Error mapping: typed SDK exceptions become an `LlmError` with a spoken message. Examples: "I can't reach Claude right now" (network), "My API key isn't working" (401), "I'm being rate limited, try again in a moment" (429), and a generic message for anything else.
- System prompt: Alfred is a concise, courteous butler-style assistant. Replies are short and meant to be read aloud, with no markdown or lists. It uses UK English. It says what it did after it uses a tool, and it doesn't claim abilities it doesn't have. The current date, time and time zone go in a separate final system text block after the cache-stable part.

### Tool layer (`tools`)
- `ToolDefinition(name, description, inputSchema: JsonObject, requiresConfirmation: Boolean)`. It mirrors MCP `Tool`.
- `ToolResult(content: List<ContentPart>, isError: Boolean)`. It mirrors MCP `CallToolResult`, and only text parts are used in M1.
- `interface ToolSource { suspend fun listTools(): List<ToolDefinition>; suspend fun callTool(name, argsJson): ToolResult }`. `LocalToolSource` wraps the `Set<LocalTool>`.
- `ToolRegistry` merges sources. If two sources define the same tool name, the first registered source wins and a warning is logged.
- `ToolLoop.run(conversation)`: call the provider, run every tool call in the reply (in parallel), add all results in **one** user message, and repeat. It stops at `EndTurn` or after **6 rounds**, when Alfred says it couldn't finish. Tool exceptions become `isError` results. Unknown tools also become error results.
- `ConfirmationHandler` interface: `suspend fun confirm(toolName, summary): Boolean`. M1 binds an implementation that always approves, and no M1 tool sets `requiresConfirmation`.
- `PushHook`: an empty interface stub for M4.
- Every call and result is logged to Logcat with the `Alfred/Tools` tag.

### Voice assistant and overlay (`assistant`)
- `AlfredVoiceInteractionService`, `AlfredSessionService` and `AlfredSession`. The manifest has `BIND_VOICE_INTERACTION` and `@xml/interaction_service` metadata, which names the session service, a `RecognitionService` stub and a settings activity. Without the stub, many devices won't list the app as an assistant option.
- `AlfredSession.onCreateContentView()` returns a `ComposeView` that shows a bottom-sheet-style card. The session acts as the lifecycle, ViewModel-store and saved-state owner for Compose.
- Closing: tapping the scrim, swiping down, or the controller reaching `Done`.
- Lock screen: M1 documents what the device does and doesn't attempt anything special. If the session shows over the keyguard, it works. Tools that start activities (alarm list) may ask Dan to unlock first.

### Conversation flow
States: `Idle → Listening → Thinking → Speaking → FollowUp(Listening) → Done`, and `Error(message)` from any state.
- Listening starts as soon as the overlay opens. Partial transcripts show live.
- When Dan stops speaking, the final text is added to the conversation and the tool loop runs (`Thinking`).
- The reply is shown and spoken. Tapping during speech stops TTS and goes straight to follow-up listening.
- After TTS finishes there is a follow-up window of `FOLLOW_UP_WINDOW_MS = 6000`. If there's no speech, the state goes to `Done` and the overlay closes.
- An error is spoken, and then the overlay closes after a short pause.
- Swiping the overlay away cancels the coroutine scope, stops TTS and the recogniser, and drops the conversation.
- The overlay shows a running transcript of the exchange.

### Speech
- `AndroidSpeechInput` wraps `SpeechRecognizer` on the main thread. It uses `LANGUAGE_MODEL_FREE_FORM`, `en-GB` and partial results, and exposes a `Flow<SpeechEvent>` (Partial, Final, Error(kind)). The error kinds are NoMatch, Network, PermissionDenied, Busy and Other.
- `AndroidSpeechOutput` keeps one `TextToSpeech` per app process (a Hilt singleton). It picks an `en-GB` voice and offers `suspend fun speak(text)`, which resumes when the utterance ends, and `stop()`.
- The `RECORD_AUDIO` permission is requested from the main app's setup screen. If it's missing, the overlay says so and points to the app.

### Tools
- `get_current_time`: no input, returns the local date/time and zone.
- `set_alarm`: `hour`, `minute`, optional `label`, optional `days` (mon–sun). It uses `AlarmClock.ACTION_SET_ALARM` with `EXTRA_SKIP_UI=true`, needs the `SET_ALARM` permission, and is started from the session via `startAssistantActivity`. The description says Alfred can't list, edit or cancel alarms.
- `show_alarms`: uses `ACTION_SHOW_ALARMS`, started with `startAssistantActivity`.
- `list_events`: `start` and `end` as ISO-8601 local date-times. It queries `CalendarContract.Instances` across all visible calendars and returns a compact list (title, start, end, location, all-day).
- `create_event`: `title`, `start`, plus either `end` or `durationMinutes` (default 60), optional `location` and `notes`. It inserts into the default calendar from settings, or the first writable Google-account calendar if none is set. Every tool and the system prompt use the device's current time zone through `java.time` (`ZoneId.systemDefault()`). At home that's Europe/London, and the clock change is handled. (My call: one zone everywhere, so Alfred stays consistent when Dan travels.)
- Calendar permissions (`READ_CALENDAR`, `WRITE_CALENDAR`) are requested from the setup screen. The settings screen lists writable calendars to pick the default.

### Samsung specifics
- On One UI, pressing and holding the side key opens Bixby by default. The setup screen walks through two steps: (1) Settings → Apps → Choose default apps → Digital assistant app → Alfred, and (2) Settings → Advanced features → Side button → Press and hold → Digital assistant. Where it can, each step has a button that opens that page. Samsung settings intents aren't guaranteed, so the generic `ACTION_VOICE_INPUT_SETTINGS` is the fallback.
- Over the lock screen and when starting activities, Samsung behaviour is checked by hand on the device and written up in `android/README.md`.

### App screens
- **Home:** a setup checklist (mic permission, calendar permission, API key set, Alfred is the default assistant), with a button for each that opens the right place. Default-assistant status is checked by comparing `Settings.Secure` `voice_interaction_service`, if readable. If not, the button is just shown. "Open assistant settings" uses `Settings.ACTION_VOICE_INPUT_SETTINGS`, with a fallback to `ACTION_MANAGE_DEFAULT_APPS_SETTINGS`.
- **Settings:** API key (masked), model, effort, and a default calendar picker.

### Testing
- JVM unit tests: `ToolLoop` with a fake `LlmProvider` (multi-round, parallel calls, error results, round cap), `ToolRegistry` merging, `ConversationController` state transitions with fake speech, the mapping in `ClaudeProvider` from Alfred types to SDK params, including payload replay, and calendar time parsing/zone handling.
- There's no instrumented test suite in M1. Each ticket's acceptance criteria are checked by hand on Dan's phone, using a checklist in `android/README.md`.

### Toolchain prerequisites
This Mac has no Android SDK, Gradle or adb. Building needs JDK 21 and the Android SDK (platform 37 or 36, build-tools, platform-tools). **Dan chose Homebrew:** `brew install openjdk@21` and `brew install --cask android-commandlinetools`, then `sdkmanager` for platform-tools, the platform and build-tools. Everything builds from the command line with the Gradle wrapper.

Installing on the phone: when Dan plugs the phone in by USB with USB debugging on, the builder installs with `./gradlew installDebug` / adb. The voice and overlay checks still need Dan to speak to the phone, so each ticket ends with a short hand-off checklist for him. (Dan confirmed he'll connect the phone by USB.)

## Left to the builder
- Exact library versions (latest stable at build time).
- Exact SDK builder calls, worked out against the installed jar.
- Compose layout details for the overlay and screens, within "plain Material 3".
- Logging format.
- Order of work within the plan, following the ticket order DEV-105 → DEV-112.
