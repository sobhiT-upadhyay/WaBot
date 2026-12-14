# CalmPing

Android notification reply assistant for WhatsApp, WhatsApp Business, Telegram, Instagram DMs, Messenger, and SMS. It drafts or sends short relationship-aware replies via Android's `RemoteInput` quick-reply actions, shares honest **Busy Status** updates, and pauses AI immediately when a partner message looks urgent.

Two flavors share the same core codebase and install side-by-side:

| Flavor | Package | Network | Engine |
|---|---|---|---|
| `cloud` | `com.sobhit.wabot` | HTTPS to your API provider | Gemini, Claude, or OpenAI key (Android Keystore) |
| `offline` | `com.sobhit.wabot.offline` | **None** (zero `INTERNET` permission) | Local `llama.cpp` (`.gguf`, `arm64-v8a`) |

---

## Project Layout

Pure-Java core (no `android.*` or `org.json.*`, tested directly on JVM):
- `app/src/main/java/com/sobhit/wabot/TextRules.java` — output cleanup, profanity/loop guards, secret redaction, English/Hinglish distress & safety regexes, media-caption stripping, emoji streak breaker
- `app/src/main/java/com/sobhit/wabot/EscalationTracker.java` — 10s burst coalescing, 3-turn escalation detection within 3 min, 30-min AI pause
- `app/src/main/java/com/sobhit/wabot/RoutingPolicy.java` — routing matrix shared by live listener and dry-run Reply Preview
- `app/src/main/java/com/sobhit/wabot/ReplyStore.java` — tiered pair store (`partner`, `family`, `friend`, `work`, `general`), SMS Hinglish token normalization, 2,000-pair cap, 1,350-char offline prompt assembler
- `app/src/main/java/com/sobhit/wabot/DraftLogic.java` — queue TTL, eviction, draft superseding, training guards, `wa.me` validation
- `app/src/main/java/com/sobhit/wabot/ChatImporter.java` — Android/iOS WhatsApp `.txt` parser, PII anonymization, and per-tier Voice Fingerprint extractor

Android runtime & UI:
- `WaListenerService.java` — `NotificationListenerService`, optional keep-alive FGS, unread cursor, generation-checked burst sending
- `SendReceiver.java` — notification quick actions offloaded off the main thread
- `Prefs.java`, `SecureStore.java`, `DraftStore.java`, `Backup.java`, `History.java`, `ActivityLog.java` — settings, encrypted API keys, queue, encrypted `.wabk` backup
- `MainActivity.java` — 4-tab UI (`HomeTab`, `PeopleTab`, `VoiceAiTab`, `ActivityDataTab`) + `GuideActivity` (`assets/guide.html`)

> **Package note:** `applicationId` remains `com.sobhit.wabot` (and `.offline`) to preserve upgrades and Android Keystore entries on existing installs.

---

## Build & Test

### Run unit tests (both flavors)

```powershell
# Windows (PowerShell)
.\tests\run_tests.ps1
```

```bash
# Linux / macOS / Git Bash
./tests/run_tests.sh
```

Both scripts auto-detect `android.jar` via `ANDROID_HOME`, `ANDROID_SDK_ROOT`, or `local.properties` and run `tests/LogicTest.java` against both `cloud` and `offline` (using `tests/stubs/dev/ffmpegkit/llama/LlamaJNI.java`).

### Build debug APKs

```powershell
$env:JAVA_HOME='C:\Program Files\Java\jdk-17'
.\gradlew.bat assembleCloudDebug assembleOfflineDebug --no-daemon
```

Outputs:
- `app/build/outputs/apk/cloud/debug/app-cloud-debug.apk`
- `app/build/outputs/apk/offline/debug/app-offline-debug.apk`

### Verify offline APK has zero network permissions

```powershell
& "$env:LOCALAPPDATA\Android\Sdk\build-tools\35.0.0\aapt2.exe" dump permissions app\build\outputs\apk\offline\debug\app-offline-debug.apk
```

Confirm there is no `INTERNET`, `ACCESS_NETWORK_STATE`, or `ACCESS_WIFI_STATE`.

> **Android 13–15 sideloading:** If Notification Access is greyed out as a *Restricted setting*, open **App Info → ⋮ → Allow restricted settings**, then enable **CalmPing listener**.

---

## Personalization

1. Set your display name and safe **Facts** in **Voice & AI**.
2. Assign contacts in **People** to the right preset: **Partner / Spouse**, **Family / Elder**, **Close Friend**, **Work / Formal**, or **Custom**.
3. Import 1-on-1 WhatsApp **"Without Media" `.txt`** exports in **Activity → Backup** under the matching tier. CalmPing automatically extracts a compact per-tier **Voice Fingerprint** (reply length, casing, punctuation, language mix, emoji rate, signature words).
4. Start in **Draft** mode for a couple of days; editing or discarding drafts trains good/avoided examples locally.

---

## More Docs

- [TESTING.md](TESTING.md) — manual device verification matrix & Hinglish eval checklist
- [TODOS.md](TODOS.md) — deferred roadmap items
- [app/src/main/assets/guide.html](app/src/main/assets/guide.html) — in-app setup guide & full `WABOT_*` error reference
