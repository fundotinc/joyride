# Gemini API & Connect with ADB (Shizuku) Setup

Joyride keeps **ChatGPT (Skydive)** and **Accessibility (`Joyride Controls`)** as defaults so existing behavior is unchanged. You can optionally switch to the **Gemini API** provider, **Connect with ADB (Shizuku)**, or both.

Joyride never creates or configures API keys, Shizuku permissions, or device security settings automatically. All credentials and authorizations are explicitly supplied and revocable by the user.

---

## Architecture Overview

- **AI provider layer** (`ProviderPreferences`):
  - `AiProvider.CHATGPT` (default): Existing OpenAI Skydive OAuth PKCE + WebRTC H.264/audio/data-channel flow (`ChatLogin`, `SkydivePeer`, `SkydiveCalls`, `kernel/runtime/skydive/*.mjs`).
  - `AiProvider.GEMINI`: Turn-based multimodal `generateContent` flow (`GeminiConfig`, `GeminiStore`, `GeminiProtocol`, `GeminiClient`, `GeminiSession`) using `MediaProjection` JPEG snapshots and strict function-call validation.
- **Control backend layer** (`ControlBackend`):
  - `ControlMode.ACCESSIBILITY` (default): `AccessibilityControlBackend` wrapping the existing `SkydiveWindows`, `SkydiveGesture`, `SkydiveEditor`, and `SkydiveOverlays` classes without behavior changes.
  - `ControlMode.ADB`: `AdbControlBackend` using the official **Shizuku API** (`dev.rikka.shizuku:api:13.1.5` & `dev.rikka.shizuku:provider:13.1.5`), `ShizukuAdbBridge`, `IShizukuAdbService.aidl`, `ShizukuAdbService`, and `AdbCommandBuilder` to invoke `/system/bin/input` directly without requiring `AccessibilityService`, overlay permissions, or a shell wrapper.

---

## 1. Gemini API Setup

1. Create your own API key in Google AI Studio or Google Cloud (Joyride does not generate or bundle keys).
2. In Joyride:
   - During setup on the sign-in screen, tap **Use Gemini API**, **or**
   - On the home screen, open **••• → AI provider → Gemini API**.
3. Enter your **API key** and optional **Model** ID (default: `gemini-2.5-flash`).
4. Tap **OK**. Joyride validates both values and encrypts them with **Android Keystore** (`AES/GCM/NoPadding`, alias `joyride.gemini`). Preferences are also excluded from cloud backup and device transfer by `app/src/main/res/xml/backup.xml`.
5. Tap **Start**, enter a task instruction, and approve the screen capture prompt.

### Security & behavior notes

- The API key is sent **only** in the `x-goog-api-key` HTTPS header to `https://generativelanguage.googleapis.com/v1beta/models/<model>:generateContent` — never in URL query strings or logs.
- Only recognized error categories (`auth`, `model_not_found`, `rate_limit`, `invalid_request`, `server_error`) are surfaced; raw API error bodies are not forwarded.
- Gemini actions (`tap`, `long_press`, `swipe`, `type_text`, `press_key`, `wait`, `done`) are strictly validated against frame bounds and an explicit key allowlist. At most one action executes per screenshot, with a cap of 25 steps per session.
- **Limitations vs. ChatGPT Skydive:** Gemini mode is a turn-based typed-task loop (no live voice microphone stream, no ink/greeting overlay).
- To remove your key, open **••• → AI provider → Gemini API → Clear key**, or tap **••• → Sign out** while Gemini is active.

---

## 2. Connect with ADB (Shizuku — No Accessibility Required)

Joyride uses the official **Shizuku API** (`rikka.shizuku.Shizuku` + `ShizukuProvider` + `Shizuku.bindUserService`) for ADB-based control instead of requiring `Joyride Controls` Accessibility access.

### Dependencies added

In `app/build.gradle.kts` (with `buildFeatures { aidl = true }`):

- `dev.rikka.shizuku:api:13.1.5`
- `dev.rikka.shizuku:provider:13.1.5`

In `app/src/main/AndroidManifest.xml`:

- `<package android:name="moe.shizuku.privileged.api"/>` under `<queries>` for Android 13+ package visibility.
- `rikka.shizuku.ShizukuProvider` with authority `${applicationId}.shizuku` and `android:permission="android.permission.INTERACT_ACROSS_USERS_FULL"`.

In `app/proguard-rules.pro`:

- Keep rule for `inc.fun.joyride.ShizukuAdbService` so release minification preserves the UserService instantiated remotely by Shizuku.

### Setup steps

1. Install **Shizuku** (`moe.shizuku.privileged.api`) manually and start it yourself (for example, via Android's **Wireless Debugging** pairing flow inside Shizuku). Joyride does not alter Developer options or security settings.
2. In Joyride:
   - During setup on the access screen, tap **Connect with ADB**, **or**
   - On the home screen, open **••• → Control method → Connect with ADB (Shizuku)**.
3. Check the live status (use **Open Shizuku** if Shizuku isn't running yet).
4. Tap **Grant** to trigger the official Shizuku permission dialog (`Shizuku.requestPermission`) and approve it.
5. Check **I authorize Joyride to use Shizuku to send taps, swipes, keys, and text on this device.**
6. Tap **OK**.

### Security boundaries & limitations

- Joyride requires **both** granted Shizuku runtime permission (`Shizuku.checkSelfPermission() == PERMISSION_GRANTED`) **and** explicit in-app confirmation (`AdbStore.userApproved`) before binding `ShizukuAdbService` or executing any action.
- If the user denies Shizuku permission, or if Shizuku stops (`OnBinderDeadListener`), Joyride stops cleanly and fails closed.
- `ShizukuAdbService` re-validates every argument list with `AdbCommandBuilder.isAllowedInputArgv` and invokes `/system/bin/input` directly via `ProcessBuilder(argv)` — **no `/system/bin/sh` shell is ever spawned**.
- `AdbCommandBuilder.textArgv` only accepts printable ASCII (`0x20–0x7E`), converting spaces to `%s`. Non-ASCII characters (e.g., emoji) and control characters/newlines are rejected rather than corrupting input.
- Because `input swipe` is atomic, phased pointer drags (`down` → `move` → `up`) buffer coordinates and emit a single `input swipe` on release (or discard on cancel).
- Unbinding or disabling Accessibility does **not** terminate an active Shizuku ADB session.
- Accessibility overlays (pointer cursor, ink drawings, status banner) are disabled in ADB mode because no `TYPE_ACCESSIBILITY_OVERLAY` window is created.
- To revoke in-app consent and switch back to Accessibility, open **••• → Control method → Connect with ADB (Shizuku) → Revoke** (and you can also revoke permission directly inside the Shizuku app).

---

## 3. Verification & Tests

Run the Node.js runtime tests (works without JDK/Android SDK):

```sh
node --test tests/*.test.mjs
```

Run the Android/JVM unit tests and lint (requires JDK 21 and Android SDK 37 with `JAVA_HOME` and `ANDROID_HOME` configured):

```sh
./gradlew testDebugUnitTest lintRelease
```

Unit tests covering these features:

- `app/src/test/java/inc/fun/joyride/GeminiProtocolTest.kt` — config/URL safety, request structure, tool response parsing, bounds & error rejection, safe error categorization.
- `app/src/test/java/inc/fun/joyride/AdbProtocolTest.kt` — `ShizukuStateResolver` gating (installed/running/v11+/permission/confirmation), coordinate scaling, direct `/system/bin/input` argv generation, key allowlist, and privileged `isAllowedInputArgv` validation rejecting shell/unsafe inputs.

Device instrumentation tests (requires a connected device with `ANDROID_SERIAL` set):

```sh
./gradlew connectedDebugAndroidTest
```

`SetupTest.bothShortcutsOpenTheSameMenuBelowMoreOptions` is updated to include `"AI provider"` and `"Control method"`.
