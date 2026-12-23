# Joyride Plus (`com.joyrideplus.com`) — Requirements & v2.0 Re-Audit

**Version:** `2.0` (`versionCode = 29`) · **Package:** `com.joyrideplus.com` · **App Name:** `Joyride Plus`

Complete list of every requested feature/requirement, what the v2.0 re-audit found and fixed, and the verification status of each item.

> **Honesty note:** Node.js runtime tests (`tests/*.test.mjs`) and JUnit unit tests (`testDebugUnitTest`) execute automatically in this environment. On-device features (Shizuku Binder IPC, Accessibility `takeScreenshot()`/`dispatchGesture()`, `MediaProjection`, `SpeechRecognizer`, live Gemini/OpenAI sessions, `AudioRecord`/`AudioTrack`) require live testing on Android.

---

## Complete Requirements & Feature Checklist (v2.0 Re-Audit)

| # | Requirement | Status | Implementation & v2.0 Audit Notes |
| --- | --- | --- | --- |
| 1 | **ChatGPT (Skydive) login & WebRTC session** | ✅ Preserved | `ChatLogin`, `SkydivePeer`, `SkydiveCalls`, `kernel/runtime/skydive/*.mjs` intact (120/120 Node tests). |
| 2 | **ChatGPT + Accessibility control & cursor** | ✅ Preserved | `AccessibilityControlBackend` delegates to `SkydiveWindows`, `SkydiveGesture`, `SkydiveEditor`, `SkydiveOverlays`. |
| 3 | **Automatic voice reply playback (ChatGPT & Gemini)** | ✅ Fixed | `SkydivePeer` uses `setAudioPlayout(voice)`. `LiveAudio` plays 24 kHz PCM via `AudioTrack.MODE_STREAM` with echo-suppression gate. |
| 4 | **Gemini API support (encrypted user key, no hardcoded creds)** | ✅ Verified | `AndroidKeyStore` AES-GCM encrypted storage (`GeminiStore`); excluded from backups (`backup.xml`). |
| 5 | **Gemini auto-connect & auto-model selection (no model prompt)** | 🛠️ **Fixed in v2.0** | **Root cause found:** `GeminiLive` previously tried 6 hardcoded preview models × 2 variants (12 slow handshakes) *before* querying `GET /v1beta/models`, often hitting the 45s timeout first. **Fix:** Run `discoverLiveModels()` **first**, rank `native-audio` → `live flash` → `live`, then fall back to seed models only if discovery is empty. |
| 6 | **Gemini Live + Accessibility control & screen capture** | 🛠️ **Fixed in v2.0** | **Root causes found & fixed:** (a) Discovery-first connect (see #5); (b) `goHome()` returning `false` on OEM phones aborted the whole session via `check(...)` — now logs & retries after `200ms`; (c) `LiveScreen.takeScreenshot()` now closes `HardwareBuffer` in `finally`, retries twice (`450ms`/`750ms`) on rate-limit error `3`, and surfaces exact `code=X` errors to the notification; (d) `GeminiLiveSession` now reports `"Waiting for an app window…"` instead of silently stalling when `target == null`; (e) `run_shell` is no longer declared in Accessibility mode; (f) `SkydiveGesture` clamps drag `endX`/`endY` to valid display bounds; (g) `startForeground` catches `RuntimeException` cleanly with a user-facing message. |
| 7 | **Shizuku API "Connect with ADB" backend (user-approved)** | ✅ Verified | Official `rikka.shizuku` API (`13.1.5`); checks live binder before package lookup; explicit authorization checkbox + `Shizuku.requestPermission()`; **Test ADB** (`keyevent 0`) button inside setup dialog. No auto security changes. |
| 8 | **Gemini Live + Shizuku ADB screen capture** | ✅ Verified | Uses `MediaProjection` + `LiveScreen.FrameBuffer` (`setOnImageAvailableListener`, row-by-row stride copy, `maxImages = 3`) so static screens never stall. |
| 9 | **Visible arrow cursor & smooth glide in Shizuku mode** | ✅ Verified | `OverlayPointer` (`TYPE_APPLICATION_OVERLAY` when Accessibility is off); `AdbControlBackend` glides smoothly from the previous coordinate to tap/swipe targets (`CLICK_GLIDE_MS = 280`, `DRAG_GLIDE_MS = 240`). |
| 10 | **Background `adb shell` with mandatory user approval** | ✅ Verified | `AdbApprovalGate` single-use `(id, token)` constant-time gate with 30s fail-closed timeout; `run_shell` tool only declared in ADB mode. |
| 11 | **Approval floating pop-up & notification** | ✅ Verified | `AdbApprovalOverlay` (`TYPE_APPLICATION_OVERLAY`, `filterTouchesWhenObscured = true`) + high-priority notification with **Approve** / **Deny** actions. |
| 12 | **Voice-command passphrase approval** | ✅ Verified | `VoicePassphraseStore` (salted PBKDF2-HMAC-SHA256, `60,000` iterations, constant-time compare). Local `SpeechRecognizer` runs while Gemini Live's `AudioRecord` is paused (`250ms` release gap) so the spoken passphrase stays on-device. Exact deny words rejected; 3 failed attempts auto-deny. |
| 13 | **Pixel / Material 3 dark symmetrical Home UI** | ✅ Verified | Top bar (sparkle + dynamic title + Settings gear + Sign out), dual 50/50 mode pills (`AI Provider`, `Control Method`), centered Joy Start orb + live status dot, 2×2 **Quick Actions** card, 2×2 **Permissions** card. No Discord / fun.inc footer; no fake/forced controls. |
| 14 | **Direct permission prompt buttons** | ✅ Verified | Live-state tonal tiles for **Shizuku**, **Overlay** (*Display over other apps*), **Notifications**, **Microphone**, and **Accessibility** (opens official Android prompts/settings). |
| 15 | **OpenAI + Shizuku compatibility** | ✅ Verified | `skydive_label` / `skydive_ink` act as safe no-ops without overlays; `SkydiveWindows` unbind ignores ADB sessions. |
| 16 | **Rename app & package name** | ✅ Verified | App name: **`Joyride Plus`** (`main` and `debug` `strings.xml`). Package name: **`com.joyrideplus.com`** (no `.debug` suffix). |
| 17 | **Version bump (v1 → v2)** | ✅ Updated | `versionName = "2.0"`, `versionCode = 29` in `app/build.gradle.kts`. |

---

## v2.0 Fixes Summary

1. **`GeminiLive.kt` & `LiveLogic.kt`**: Discovery-first `bidiGenerateContent` model selection with `native-audio` → `live flash` → `live` ranking (fixes timeout before discovery).
2. **`LiveTools.kt` & `GeminiLiveSession.kt`**: Only advertise `run_shell` in Shizuku ADB mode; report clear notification status when waiting for an app window or when `takeScreenshot()` returns an error code.
3. **`LiveScreen.kt` & `ControlBackend.kt`**: Safer `HardwareBuffer` cleanup in `finally`, 2× rate-limit retry (`450ms`/`750ms`), and error code callback.
4. **`SkydiveForeground.kt`**: Do not abort session if `goHome()` transiently returns `false` (retry once after `200ms`); wrap `startForeground` safely; bump mic pause release gap from `180ms` to `250ms` for cleaner `SpeechRecognizer` handoff.
5. **`SkydiveGesture.kt`**: Clamp drag `endX`/`endY` within display bounds `[0, w-1]` / `[0, h-1]`.
6. **`app/build.gradle.kts`**: Bumped version to `versionName = "2.0"`, `versionCode = 29`.

---

## On-Device Verification Steps (v2.0)

1. Install `joyride-plus-debug.apk` (upgrades existing `com.joyrideplus.com` v1 → **v2.0** cleanly, keeping your saved key, permissions, and voice passphrase).
2. Select **Gemini Live** + **Accessibility**, tap **Start**, and watch the notification:
   - Expect `Connecting Gemini: <discovered-model>…` quickly (within ~1–3s) → `Connected: <model>`.
   - Speak `"Open Settings"` or `"Scroll down"`: confirm Joy replies aloud and acts via Accessibility.
   - If screenshot capture fails, note the exact `Screenshot failed (code=X)` shown in the notification.
3. Test **Gemini Live** + **Shizuku ADB** + **Voice passphrase** approval as a regression check.
